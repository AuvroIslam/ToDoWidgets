package com.simpletodo.sync

import android.content.Context
import android.util.Log
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import com.simpletodo.data.TodoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.util.Date

private const val TAG = "SyncEngine"

sealed interface SyncStatus {
    /** Not signed in, or this build has no cloud configuration. */
    data object Off : SyncStatus
    data object Syncing : SyncStatus
    data class Synced(val at: Long) : SyncStatus
    data class Offline(val lastAt: Long) : SyncStatus
    data class Failed(val message: String, val lastAt: Long) : SyncStatus
}

enum class SyncOutcome { DONE, SKIPPED, OFFLINE, FAILED }

/**
 * Brings this phone and the cloud into agreement.
 *
 * The phone's own file stays the source of truth for everything on screen — the widgets never wait
 * on the network. A sync run:
 *  1. reads what changed in the cloud since the last run (all of it, the first time);
 *  2. merges each of those lists with this phone's copy ([SyncMerge]);
 *  3. in one transaction, re-reads and writes back every list that this phone has changed or that
 *     the merge improved, plus the list order if it was rearranged here;
 *  4. writes the merged lists into the phone's file, merging again with anything edited meanwhile.
 *
 * Runs are serialised, and safe to repeat or abandon half way: a run that is cancelled after its
 * transaction committed finds nothing left to write the next time.
 */
class SyncEngine(
    private val context: Context,
    private val repository: TodoRepository,
    private val state: SyncStateStore,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {

    private val mutex = Mutex()
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Off)
    val status: StateFlow<SyncStatus> = _status

    private var listener: ListenerRegistration? = null

    /** Runs [block] with no sync in flight, e.g. so deleting the account cannot race a push. */
    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    fun markSignedOut() {
        stopListening()
        _status.value = SyncStatus.Off
    }

    suspend fun sync(prefetched: List<DocumentSnapshot>? = null): SyncOutcome = mutex.withLock {
        val user = CloudConfig.auth(context)?.currentUser
        val db = CloudConfig.firestore(context)
        if (user == null || db == null) {
            _status.value = SyncStatus.Off
            return@withLock SyncOutcome.SKIPPED
        }
        state.bindTo(user.uid)
        _status.value = SyncStatus.Syncing
        try {
            run(db.collection("users").document(user.uid), prefetched)
            _status.value = SyncStatus.Synced(state.lastSyncAt)
            SyncOutcome.DONE
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                _status.value = SyncStatus.Offline(state.lastSyncAt)
                SyncOutcome.OFFLINE
            } else {
                Log.w(TAG, "Sync failed: ${e.code}", e)
                _status.value = SyncStatus.Failed(describe(e.code), state.lastSyncAt)
                SyncOutcome.FAILED
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Sync failed", e)
            _status.value = SyncStatus.Failed("Something went wrong. It will try again.", state.lastSyncAt)
            SyncOutcome.FAILED
        }
    }

    private suspend fun run(userDoc: DocumentReference, prefetched: List<DocumentSnapshot>?) {
        val listsCol = userDoc.collection("lists")
        val firstSync = !state.initialSyncDone

        // 1. What changed in the cloud.
        val docs: List<DocumentSnapshot> = if (prefetched != null && !firstSync) {
            prefetched
        } else {
            val cursor = state.cursor
            val query = if (firstSync || cursor <= 0L) {
                listsCol
            } else {
                listsCol.whereGreaterThan(FirestoreCodec.SERVER_UPDATED, Timestamp(Date(cursor - CURSOR_OVERLAP_MS)))
            }
            query.get(Source.SERVER).await().documents
        }
        val remote = docs.mapNotNull { FirestoreCodec.decodeList(it.id, it.data) }.associateBy { it.id }
        val cursor = docs.maxOfOrNull { FirestoreCodec.serverUpdatedMillis(it.data) } ?: 0L

        // 2. Merge, and work out what has to go back up.
        val local = repository.current()
        val t = now()
        val remoteLive = remote.values.filter { !it.isDeleted }
        val seed = if (firstSync && remoteLive.isNotEmpty()) SyncMapping.untouchedSeed(local) else null
        val seedTarget = remoteLive.minByOrNull { it.createdAt }?.id
        val localLists = SyncMapping.syncLists(local).filterKeys { it != seed }

        val dirty = localLists.filter { (id, list) -> state.fingerprint(id) != list.fingerprint() }.keys
        val merged = HashMap<String, SyncList>()
        val toPush = LinkedHashSet<String>()
        for (id in remote.keys + dirty) {
            val result = SyncMerge.merge(localLists[id], remote[id], t) ?: continue
            merged[id] = result
            // A list read just now and already in agreement needs no transaction; anything else is
            // re-read inside one, so a write from the PC in the meantime is merged, not overwritten.
            if (id !in remote || result != remote[id]) toPush += id
        }

        val localRoot = SyncRoot(local.lists.filter { it.id != seed }.map { it.id }, local.listOrderUpdatedAt)
        val rootDirty = local.listOrderUpdatedAt != state.syncedListOrderAt

        // 3. One transaction for everything that needs writing.
        val db = userDoc.firestore
        val (pushed, root) = db.runTransaction { tx ->
            val rootSnap = tx.get(userDoc)
            val fresh = toPush.associateWith { tx.get(listsCol.document(it)) }
            val out = HashMap<String, SyncList>()
            val writes = ArrayList<Pair<DocumentReference, Map<String, Any?>>>()
            for (id in toPush) {
                val remoteNow = FirestoreCodec.decodeList(id, fresh.getValue(id).data)
                val result = SyncMerge.merge(localLists[id], remoteNow, t) ?: continue
                out[id] = result
                if (result != remoteNow) writes += listsCol.document(id) to FirestoreCodec.encodeList(result)
            }
            val known = localLists + merged + out
            val remoteRoot = FirestoreCodec.decodeRoot(rootSnap.data)
            val rootResult = SyncMerge.mergeRoot(
                local = localRoot,
                remote = remoteRoot,
                live = known.filterValues { !it.isDeleted }.mapValues { it.value.createdAt },
                deleted = known.filterValues { it.isDeleted }.keys,
            )
            if (rootDirty && rootResult != remoteRoot) writes += userDoc to FirestoreCodec.encodeRoot(rootResult)
            for ((ref, data) in writes) tx.set(ref, data)
            out to rootResult
        }.await()
        merged.putAll(pushed)

        // 4. Into the phone's own file.
        val final = repository.applySync { current ->
            val base = if (seed != null && seedTarget != null) {
                SyncMapping.dropUntouchedSeed(current, seed, seedTarget)
            } else {
                current
            }
            SyncMapping.apply(base, merged.values, root, now())
        }

        state.commit(
            fingerprintsNow = merged.mapValues { SyncMapping.syncedFingerprint(it.value) },
            keep = SyncMapping.syncLists(final).keys,
            cursor = cursor,
            listOrderAt = maxOf(local.listOrderUpdatedAt, root.listOrderUpdatedAt),
            at = now(),
        )
    }

    /**
     * While the app is on screen, changes made on the PC arrive within a second or two instead of
     * waiting for the next background run. Started and stopped with the app's visibility.
     */
    fun startListening() {
        if (listener != null) return
        val user = CloudConfig.auth(context)?.currentUser ?: return
        val db = CloudConfig.firestore(context) ?: return
        state.bindTo(user.uid)
        val listsCol = db.collection("users").document(user.uid).collection("lists")
        val since = state.cursor
        val query = if (since > 0L) {
            listsCol.whereGreaterThan(FirestoreCodec.SERVER_UPDATED, Timestamp(Date(since - CURSOR_OVERLAP_MS)))
        } else {
            listsCol
        }
        listener = query.addSnapshotListener { snapshot, error ->
            if (error != null) {
                Log.w(TAG, "Listener stopped: ${error.code}")
                stopListening()
                return@addSnapshotListener
            }
            if (snapshot == null || snapshot.metadata.isFromCache) return@addSnapshotListener
            val changed = snapshot.documentChanges
                .filter { it.type != DocumentChange.Type.REMOVED }
                .map { it.document }
            if (changed.isNotEmpty()) scope.launch { sync(prefetched = changed) }
        }
        // Anything edited here while the app was away goes up now, not at the next background run.
        scope.launch { sync() }
    }

    fun stopListening() {
        listener?.remove()
        listener = null
    }

    private fun describe(code: FirebaseFirestoreException.Code): String = when (code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED -> "The cloud refused the change. Try signing in again."
        FirebaseFirestoreException.Code.UNAUTHENTICATED -> "Signed out. Sign in again to keep syncing."
        FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> "The cloud is busy. It will try again later."
        else -> "Could not sync. It will try again."
    }

    private companion object {
        /**
         * The cloud's change cursor is read back with a minute of overlap. Re-reading a few lists
         * costs nothing (merging a list with itself changes nothing), and it means a write whose
         * server time lands just behind one already seen can never be skipped.
         */
        const val CURSOR_OVERLAP_MS = 60_000L
    }
}
