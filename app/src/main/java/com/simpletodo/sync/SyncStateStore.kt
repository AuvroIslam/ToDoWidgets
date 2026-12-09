package com.simpletodo.sync

import android.content.Context
import org.json.JSONObject

/**
 * What sync remembers between runs, per account: which lists were last seen in what state, and how
 * far through the cloud's changes it has read.
 *
 * Kept apart from the task file so that this bookkeeping never bumps the widgets' revision.
 */
class SyncStateStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Any()
    private var fingerprints: MutableMap<String, String>? = null

    /** The account this state belongs to; null when signed out. */
    val uid: String? get() = prefs.getString(KEY_UID, null)

    /** Starts over when the signed-in account is not the one this state was built for. */
    fun bindTo(uid: String) = synchronized(lock) {
        if (prefs.getString(KEY_UID, null) == uid) return@synchronized
        prefs.edit().clear().putString(KEY_UID, uid).apply()
        fingerprints = null
    }

    fun clear() = synchronized(lock) {
        prefs.edit().clear().apply()
        fingerprints = null
    }

    val initialSyncDone: Boolean get() = prefs.getBoolean(KEY_INITIAL_DONE, false)

    /** Server time (epoch ms) of the newest cloud change already read. */
    val cursor: Long get() = prefs.getLong(KEY_CURSOR, 0L)

    val lastSyncAt: Long get() = prefs.getLong(KEY_LAST_SYNC, 0L)

    /** The list order's stamp as of the last sync; a different one locally means a reorder to push. */
    val syncedListOrderAt: Long get() = prefs.getLong(KEY_LIST_ORDER_AT, -1L)

    fun fingerprint(listId: String): String? = synchronized(lock) { loadFingerprints()[listId] }

    fun commit(
        fingerprintsNow: Map<String, String>,
        keep: Set<String>,
        cursor: Long,
        listOrderAt: Long,
        at: Long,
    ) = synchronized(lock) {
        val map = loadFingerprints()
        map.putAll(fingerprintsNow)
        map.keys.retainAll(keep)
        prefs.edit()
            .putString(KEY_FINGERPRINTS, JSONObject(map as Map<*, *>).toString())
            .putLong(KEY_CURSOR, maxOf(cursor, this.cursor))
            .putLong(KEY_LIST_ORDER_AT, listOrderAt)
            .putLong(KEY_LAST_SYNC, at)
            .putBoolean(KEY_INITIAL_DONE, true)
            .apply()
    }

    private fun loadFingerprints(): MutableMap<String, String> {
        fingerprints?.let { return it }
        val map = HashMap<String, String>()
        runCatching {
            val obj = JSONObject(prefs.getString(KEY_FINGERPRINTS, null) ?: "{}")
            for (key in obj.keys()) map[key] = obj.getString(key)
        }
        fingerprints = map
        return map
    }

    private companion object {
        const val PREFS = "cloud_sync_state"
        const val KEY_UID = "uid"
        const val KEY_INITIAL_DONE = "initial_done"
        const val KEY_CURSOR = "cursor"
        const val KEY_LAST_SYNC = "last_sync"
        const val KEY_LIST_ORDER_AT = "list_order_at"
        const val KEY_FINGERPRINTS = "fingerprints"
    }
}
