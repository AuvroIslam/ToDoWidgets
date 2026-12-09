package com.simpletodo.sync

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.memoryCacheSettings
import com.simpletodo.BuildConfig

/**
 * Firebase, started by hand and only when it is needed.
 *
 * The values come from `app/google-services.json` at build time (see app/build.gradle.kts). A
 * build without that file has none, and then [isConfigured] is false and the app simply offers
 * no sign-in — it is the same local-only app it always was.
 *
 * Firebase's own start-up provider is removed in the manifest: someone who never signs in should
 * not pay for Firebase starting on every launch and every widget tap.
 */
object CloudConfig {

    val isConfigured: Boolean
        get() = BuildConfig.FIREBASE_APP_ID.isNotBlank() &&
            BuildConfig.FIREBASE_API_KEY.isNotBlank() &&
            BuildConfig.FIREBASE_PROJECT_ID.isNotBlank() &&
            BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    val webClientId: String get() = BuildConfig.GOOGLE_WEB_CLIENT_ID

    /** Where the PC app is downloaded from. Shown on the "Connect a PC" step. */
    const val DESKTOP_DOWNLOAD_URL = "https://github.com/AuvroIslam/ToDoWidgets/releases/latest"

    @Volatile private var app: FirebaseApp? = null
    @Volatile private var firestore: FirebaseFirestore? = null

    fun app(context: Context): FirebaseApp? {
        if (!isConfigured) return null
        app?.let { return it }
        return synchronized(this) {
            app ?: run {
                val appContext = context.applicationContext
                FirebaseApp.getApps(appContext).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
                    ?: FirebaseApp.initializeApp(
                        appContext,
                        FirebaseOptions.Builder()
                            .setApiKey(BuildConfig.FIREBASE_API_KEY)
                            .setApplicationId(BuildConfig.FIREBASE_APP_ID)
                            .setProjectId(BuildConfig.FIREBASE_PROJECT_ID)
                            .build(),
                    )
            }.also { app = it }
        }
    }

    fun auth(context: Context): FirebaseAuth? = app(context)?.let { FirebaseAuth.getInstance(it) }

    fun firestore(context: Context): FirebaseFirestore? {
        firestore?.let { return it }
        val firebase = app(context) ?: return null
        return synchronized(this) {
            firestore ?: FirebaseFirestore.getInstance(firebase).also { db ->
                // The phone already keeps every list on disk for the widgets; a second, Firestore-
                // owned copy would only be another thing to fall out of step. Memory cache only.
                db.firestoreSettings = firestoreSettings { setLocalCacheSettings(memoryCacheSettings {}) }
                firestore = db
            }
        }
    }
}
