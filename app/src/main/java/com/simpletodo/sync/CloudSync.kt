package com.simpletodo.sync

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.simpletodo.data.TodoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

private const val TAG = "CloudSync"

data class CloudUser(val uid: String, val email: String?, val name: String?)

/** [available] is false in a build without a cloud configuration: then nothing is offered at all. */
data class AccountState(val available: Boolean, val user: CloudUser?)

/** Why a sign-in did not complete, worded for the person holding the phone. */
class SignInProblem(message: String) : Exception(message)

/**
 * The optional account: Google sign-in, and everything that hangs off being signed in.
 *
 * Signing in is never required. Without it the app is exactly the local-only app it always was —
 * Firebase is not even started (see [CloudConfig]). With it, the lists on this phone are merged
 * into the account (nothing is replaced) and kept in step with any PC linked to it.
 */
class CloudSync(
    private val context: Context,
    repository: TodoRepository,
    private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val syncState = SyncStateStore(context)

    val engine = SyncEngine(context, repository, syncState, scope)
    val links = DeviceLinks(context)

    private val _account = MutableStateFlow(AccountState(CloudConfig.isConfigured, null))
    val account: StateFlow<AccountState> = _account

    @Volatile private var authAttached = false
    @Volatile private var foreground = false

    /**
     * Whether to do anything at all. Read from a flag rather than from Firebase so a widget tap on
     * a phone that never signed in does not start Firebase just to find that out.
     */
    val isSignedIn: Boolean get() = CloudConfig.isConfigured && prefs.getBoolean(KEY_SIGNED_IN, false)

    /** From Application.onCreate. Cheap, and a no-op unless signed in. */
    fun start() {
        if (!isSignedIn) return
        attachAuth()
        SyncScheduler.ensurePeriodic(context)
    }

    /** Opening the account screen: starts Firebase so the screen can show who is signed in. */
    fun prepare() {
        if (CloudConfig.isConfigured) attachAuth()
    }

    fun onLocalEdit() {
        if (isSignedIn) SyncScheduler.requestSoon(context)
    }

    fun onForeground() {
        foreground = true
        if (isSignedIn) {
            attachAuth()
            engine.startListening()
        }
    }

    fun onBackground() {
        foreground = false
        engine.stopListening()
    }

    fun syncNow() {
        if (isSignedIn) scope.launch { engine.sync() }
    }

    private fun attachAuth() {
        if (authAttached) return
        val auth = CloudConfig.auth(context) ?: return
        synchronized(this) {
            if (authAttached) return
            authAttached = true
            auth.addAuthStateListener(::onAuthChanged)
        }
    }

    private fun onAuthChanged(auth: FirebaseAuth) {
        val user = auth.currentUser
        _account.value = AccountState(
            available = true,
            user = user?.let { CloudUser(it.uid, it.email, it.displayName) },
        )
        // Signed out from underneath the app — the account was deleted or disabled elsewhere.
        if (user == null && prefs.getBoolean(KEY_SIGNED_IN, false)) {
            Log.i(TAG, "Session ended outside the app")
            finishSignOut()
        }
    }

    // -------------------------------------------------------------- sign in

    /** Shows Google's account picker. Throws [SignInProblem] with a message worth showing. */
    suspend fun signIn(activity: Activity) {
        val auth = CloudConfig.auth(context) ?: throw SignInProblem("Sync is not available in this build.")
        attachAuth()
        val token = googleIdToken(activity)
        try {
            auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
        } catch (e: FirebaseNetworkException) {
            throw SignInProblem("No connection. Connect to the internet and try again.")
        } catch (e: Exception) {
            Log.w(TAG, "Firebase sign-in failed", e)
            throw SignInProblem("Could not sign in. Try again.")
        }
        prefs.edit().putBoolean(KEY_SIGNED_IN, true).apply()
        SyncScheduler.ensurePeriodic(context)
        if (foreground) engine.startListening() else scope.launch { engine.sync() }
    }

    /** Lists on this phone stay exactly as they are; they just stop syncing. */
    suspend fun signOut() {
        runCatching { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
        CloudConfig.auth(context)?.signOut()
        finishSignOut()
    }

    /**
     * Deletes everything this account holds in the cloud, unlinks every PC, then the account itself.
     * The lists on this phone are left alone. Google is asked to confirm the account first, which
     * is both a safeguard and what Firebase requires before deleting a sign-in.
     */
    suspend fun deleteAccount(activity: Activity) {
        val auth = CloudConfig.auth(context) ?: return
        val user = auth.currentUser ?: return finishSignOut()
        val db = CloudConfig.firestore(context) ?: return
        val token = googleIdToken(activity)
        try {
            user.reauthenticate(GoogleAuthProvider.getCredential(token, null)).await()
            engine.stopListening()
            SyncScheduler.cancelAll(context)
            engine.exclusive {
                val userDoc = db.collection("users").document(user.uid)
                val docs = userDoc.collection("lists").get().await().documents +
                    userDoc.collection("devices").get().await().documents
                docs.map { it.reference }.chunked(400).forEach { chunk ->
                    db.batch().apply { chunk.forEach { delete(it) } }.commit().await()
                }
                userDoc.delete().await()
            }
            user.delete().await()
        } catch (e: FirebaseNetworkException) {
            throw SignInProblem("No connection. Connect to the internet and try again.")
        } catch (e: Exception) {
            Log.w(TAG, "Account deletion failed", e)
            throw SignInProblem("Could not delete the account. Try again.")
        }
        runCatching { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
        auth.signOut()
        finishSignOut()
    }

    private fun finishSignOut() {
        prefs.edit().putBoolean(KEY_SIGNED_IN, false).apply()
        SyncScheduler.cancelAll(context)
        engine.markSignedOut()
        syncState.clear()
        _account.value = AccountState(CloudConfig.isConfigured, null)
    }

    private suspend fun googleIdToken(activity: Activity): String {
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(CloudConfig.webClientId).build())
            .build()
        val credential = try {
            CredentialManager.create(activity).getCredential(activity, request).credential
        } catch (e: GetCredentialCancellationException) {
            throw SignInProblem("")
        } catch (e: NoCredentialException) {
            throw SignInProblem("No Google account on this phone. Add one in Settings, then try again.")
        } catch (e: GetCredentialException) {
            Log.w(TAG, "Credential Manager failed: ${e.type}", e)
            throw SignInProblem("Google sign-in is not available right now. Try again.")
        }
        if (credential is CustomCredential &&
            credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) {
            return runCatching { GoogleIdTokenCredential.createFrom(credential.data).idToken }
                .getOrElse { throw SignInProblem("Google sign-in returned something unexpected. Try again.") }
        }
        throw SignInProblem("Google sign-in returned something unexpected. Try again.")
    }

    private companion object {
        const val PREFS = "cloud_account"
        const val KEY_SIGNED_IN = "signed_in"
    }
}
