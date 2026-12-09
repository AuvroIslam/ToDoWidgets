package com.simpletodo.sync

import android.content.Context
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.tasks.await

data class LinkedDevice(val id: String, val name: String, val linkedAt: Long)

sealed interface LinkResult {
    data class Linked(val deviceName: String) : LinkResult
    data class Refused(val message: String) : LinkResult
}

/**
 * Linking a PC to this account, without the PC ever signing in.
 *
 * The PC app signs in anonymously and publishes a short code at `pairCodes/{code}` carrying its own
 * anonymous id. Typing that code here does two things in one batch: it writes
 * `users/{uid}/devices/{pcId}` — which the security rules (firebase/firestore.rules) treat as "this
 * PC may read and write this account's lists" — and marks the code as claimed, which is how the PC
 * learns whose lists to show.
 *
 * The approval always happens on the signed-in phone. Guessing codes from a PC gets nowhere: a PC
 * can only *offer* a code, never claim one.
 */
class DeviceLinks(private val context: Context) {

    fun devices(): Flow<List<LinkedDevice>> {
        val uid = CloudConfig.auth(context)?.currentUser?.uid ?: return flowOf(emptyList())
        val db = CloudConfig.firestore(context) ?: return flowOf(emptyList())
        return callbackFlow {
            val registration = db.collection("users").document(uid).collection("devices")
                .addSnapshotListener { snapshot, error ->
                    if (error != null || snapshot == null) return@addSnapshotListener
                    val devices = snapshot.documents.map { doc ->
                        LinkedDevice(
                            id = doc.id,
                            name = doc.getString("name")?.take(NAME_MAX)?.ifBlank { null } ?: "PC",
                            linkedAt = doc.getTimestamp("linkedAt")?.toDate()?.time ?: 0L,
                        )
                    }.sortedBy { it.linkedAt }
                    trySend(devices)
                }
            awaitClose { registration.remove() }
        }
    }

    suspend fun link(rawCode: String): LinkResult {
        val code = normaliseCode(rawCode)
            ?: return LinkResult.Refused("A code is $CODE_LENGTH letters and numbers, like K7M2-QX9P.")
        val user = CloudConfig.auth(context)?.currentUser
            ?: return LinkResult.Refused("Sign in first.")
        val db = CloudConfig.firestore(context) ?: return LinkResult.Refused("Sync is not available.")

        val ref = db.collection("pairCodes").document(code)
        val offer = try {
            ref.get(Source.SERVER).await()
        } catch (e: FirebaseFirestoreException) {
            return LinkResult.Refused(networkMessage(e))
        }
        if (!offer.exists()) {
            return LinkResult.Refused("No PC is showing that code. Check it against the one on the PC.")
        }
        val pcId = offer.getString("pcUid")
            ?: return LinkResult.Refused("That code is not valid. Ask the PC for a new one.")
        if (offer.contains("ownerUid")) {
            return LinkResult.Refused("That code has already been used. The PC will show a new one.")
        }
        val expires = offer.getTimestamp("expiresAt")
        if (expires == null || expires < Timestamp.now()) {
            return LinkResult.Refused("That code has expired. The PC shows a new one every few minutes.")
        }
        val name = offer.getString("deviceName")?.trim()?.take(NAME_MAX)?.ifBlank { null } ?: "PC"

        return try {
            db.batch()
                .set(
                    db.collection("users").document(user.uid).collection("devices").document(pcId),
                    mapOf(
                        "name" to name,
                        "platform" to (offer.getString("platform")?.take(20) ?: "windows"),
                        "linkedAt" to FieldValue.serverTimestamp(),
                    ),
                )
                .update(
                    ref,
                    mapOf(
                        "ownerUid" to user.uid,
                        // Shown on the PC as "Connected to …", so the right account is visibly the one.
                        "ownerName" to (user.email ?: user.displayName ?: "your account"),
                        "claimedAt" to FieldValue.serverTimestamp(),
                    ),
                )
                .commit()
                .await()
            LinkResult.Linked(name)
        } catch (e: FirebaseFirestoreException) {
            LinkResult.Refused(
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    "That code has expired or was already used. The PC will show a new one."
                } else {
                    networkMessage(e)
                },
            )
        }
    }

    /** The PC loses access the moment this lands; it goes back to showing a code. */
    suspend fun unlink(deviceId: String) {
        val uid = CloudConfig.auth(context)?.currentUser?.uid ?: return
        val db = CloudConfig.firestore(context) ?: return
        db.collection("users").document(uid).collection("devices").document(deviceId).delete().await()
    }

    private fun networkMessage(e: FirebaseFirestoreException) =
        if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
            "No connection. Connect to the internet and try again."
        } else {
            "Could not connect the PC. Try again."
        }

    companion object {
        const val CODE_LENGTH = 8

        /** No 0/O or 1/I: a code is read off one screen and typed into another. Same as the PC's. */
        const val CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

        private const val NAME_MAX = 60

        /** Upper-cases and drops spaces and dashes; null unless what is left is a whole code. */
        fun normaliseCode(raw: String): String? {
            val code = raw.uppercase().filter { it.isLetterOrDigit() }
            return code.takeIf { it.length == CODE_LENGTH && it.all { c -> c in CODE_ALPHABET } }
        }
    }
}
