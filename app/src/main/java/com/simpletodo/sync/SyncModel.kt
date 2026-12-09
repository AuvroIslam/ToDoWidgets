package com.simpletodo.sync

import com.simpletodo.data.TodoLimits
import java.security.MessageDigest

/**
 * The cloud copy of a list: one Firestore document per list, tasks held in a map by id.
 *
 * This is the shape both the phone and the PC app read and write, so it is kept deliberately plain
 * — see `desktop/src/model.ts` for the same structure on the other side. Nothing in here knows
 * about Firebase; [FirestoreCodec] does the conversion.
 */
data class SyncTask(
    val id: String,
    val title: String,
    val done: Boolean,
    val createdAt: Long,
    val completedAt: Long?,
    val url: String?,
    val updatedAt: Long,
)

data class SyncList(
    val id: String,
    val name: String,
    val accent: Int,
    val createdAt: Long,
    val daily: Boolean,
    val resetDay: Long,
    /** When name/colour/daily last changed. */
    val updatedAt: Long,
    /** Task ids, top to bottom. May name tasks that no longer exist; [SyncMerge] tidies it. */
    val order: List<String>,
    val orderUpdatedAt: Long,
    val tasks: Map<String, SyncTask>,
    val deletedTasks: Map<String, Long>,
    /** Set when the whole list was deleted; everything else is then empty. */
    val deletedAt: Long? = null,
) {
    val isDeleted: Boolean get() = deletedAt != null

    /** The newest stamp anywhere in the list: what a deletion has to be newer than to stick. */
    val lastActivity: Long
        get() = maxOf(updatedAt, orderUpdatedAt, tasks.values.maxOfOrNull { it.updatedAt } ?: 0L)

    /**
     * A stable digest of the content, used to tell whether a list changed since it was last synced
     * without keeping a whole second copy of it on disk.
     */
    fun fingerprint(): String {
        val text = buildString {
            append(id).append('|').append(deletedAt).append('|')
            if (deletedAt == null) {
                append(name).append('|').append(accent).append('|').append(createdAt).append('|')
                append(daily).append('|').append(resetDay).append('|').append(updatedAt).append('|')
                append(order.joinToString(",")).append('|').append(orderUpdatedAt).append('|')
                for (task in tasks.values.sortedBy { it.id }) {
                    append(task.id).append(':').append(task.title.length).append(':').append(task.title)
                    append(':').append(task.done).append(':').append(task.createdAt)
                    append(':').append(task.completedAt).append(':').append(task.url)
                    append(':').append(task.updatedAt).append(';')
                }
                append('|')
                for ((taskId, at) in deletedTasks.entries.sortedBy { it.key }) {
                    append(taskId).append('=').append(at).append(';')
                }
            }
        }
        return sha256(text)
    }

    companion object {
        fun tombstone(id: String, deletedAt: Long) = SyncList(
            id = id,
            name = "",
            accent = 0,
            createdAt = 0L,
            daily = false,
            resetDay = 0L,
            updatedAt = deletedAt,
            order = emptyList(),
            orderUpdatedAt = 0L,
            tasks = emptyMap(),
            deletedTasks = emptyMap(),
            deletedAt = deletedAt,
        )
    }
}

/** The account-wide document: just the order the lists are shown in. */
data class SyncRoot(
    val listOrder: List<String>,
    val listOrderUpdatedAt: Long,
) {
    fun fingerprint(): String = sha256(listOrder.joinToString(",") + "|" + listOrderUpdatedAt)
}

/**
 * Settles two copies of the same list into one.
 *
 * The rule throughout is "the later change wins", applied as finely as the data allows: per task,
 * per list's settings, per list's order. So ticking one task on the PC while renaming the list on
 * the phone keeps both. Deletions are stamps too, and win over anything older than themselves.
 *
 * The result is always normalised, so `merge(x, x) == normalise(x)` and merging a result again
 * changes nothing — the property that stops two devices writing the same list back and forth.
 */
object SyncMerge {

    fun merge(a: SyncList?, b: SyncList?, now: Long): SyncList? {
        if (a == null) return b?.let { normalise(it, now) }
        if (b == null) return normalise(a, now)

        val deletedAt = maxOfNullable(a.deletedAt, b.deletedAt)
        val alive = when {
            a.isDeleted && b.isDeleted -> null
            a.isDeleted -> b
            b.isDeleted -> a
            else -> mergeAlive(a, b, now)
        }
        if (alive == null) return SyncList.tombstone(a.id, deletedAt!!)
        // A list edited after it was deleted elsewhere comes back: the edit is the newer intent.
        if (deletedAt != null && deletedAt >= alive.lastActivity) return SyncList.tombstone(a.id, deletedAt)
        return normalise(alive, now)
    }

    private fun mergeAlive(a: SyncList, b: SyncList, now: Long): SyncList {
        val meta = if (b.updatedAt > a.updatedAt || (b.updatedAt == a.updatedAt && metaKey(b) > metaKey(a))) b else a

        val tasks = LinkedHashMap<String, SyncTask>()
        val deleted = LinkedHashMap<String, Long>()
        val ids = LinkedHashSet<String>().apply {
            addAll(a.tasks.keys); addAll(b.tasks.keys); addAll(a.deletedTasks.keys); addAll(b.deletedTasks.keys)
        }
        for (id in ids) {
            val task = newer(a.tasks[id], b.tasks[id])
            val tomb = maxOfNullable(a.deletedTasks[id], b.deletedTasks[id])
            if (tomb != null && (task == null || tomb >= task.updatedAt)) {
                deleted[id] = tomb
            } else if (task != null) {
                tasks[id] = task
            }
        }

        // Equal stamps are common — neither side ever dragged — and then the two orders differ only
        // by tasks added on one side, which normalising places the same way whichever wins. The
        // tie-break only has to be the same on both devices.
        val orderWinner = if (
            b.orderUpdatedAt > a.orderUpdatedAt ||
            (b.orderUpdatedAt == a.orderUpdatedAt && b.order.joinToString(",") > a.order.joinToString(","))
        ) b else a
        return meta.copy(
            order = orderWinner.order,
            orderUpdatedAt = maxOf(a.orderUpdatedAt, b.orderUpdatedAt),
            tasks = tasks,
            deletedTasks = deleted,
            deletedAt = null,
        )
    }

    /** Drops expired tombstones and makes [SyncList.order] name exactly the tasks there are. */
    fun normalise(list: SyncList, now: Long): SyncList {
        if (list.isDeleted) return list
        val cutoff = now - TodoLimits.TOMBSTONE_TTL_MS
        val deleted = list.deletedTasks.filter { (id, at) -> at >= cutoff && id !in list.tasks }
        return list.copy(order = orderOf(list.order, list.tasks), deletedTasks = deleted)
    }

    /**
     * [order] cleaned up against the tasks that exist: unknown ids dropped, and tasks it does not
     * mention — added on another device since that order was set — put on top, newest first,
     * which is where adding a task puts it anyway.
     */
    fun orderOf(order: List<String>, tasks: Map<String, SyncTask>): List<String> {
        val known = order.filter { it in tasks }.distinct()
        val knownSet = known.toHashSet()
        val missing = tasks.values
            .filter { it.id !in knownSet }
            .sortedWith(compareByDescending<SyncTask> { it.createdAt }.thenBy { it.id })
            .map { it.id }
        return missing + known
    }

    /**
     * The list order to keep: the later one set by hand, minus lists known to be deleted, with
     * lists it does not mention added at the end, oldest first — where a new list goes.
     *
     * Ids the order names but this device has not seen yet are kept, not dropped: they are lists
     * another device has just made, and dropping them would undo that device's ordering.
     */
    fun mergeRoot(
        local: SyncRoot,
        remote: SyncRoot?,
        live: Map<String, Long>,
        deleted: Set<String>,
    ): SyncRoot {
        val winner = if (remote != null && remote.listOrderUpdatedAt > local.listOrderUpdatedAt) remote else local
        val order = winner.listOrder.filter { it !in deleted }.distinct()
        val inOrder = order.toHashSet()
        val missing = live.entries
            .filter { it.key !in inOrder }
            .sortedWith(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .map { it.key }
        return SyncRoot(
            listOrder = order + missing,
            listOrderUpdatedAt = maxOf(local.listOrderUpdatedAt, remote?.listOrderUpdatedAt ?: 0L),
        )
    }

    private fun newer(a: SyncTask?, b: SyncTask?): SyncTask? = when {
        a == null -> b
        b == null -> a
        b.updatedAt > a.updatedAt -> b
        b.updatedAt < a.updatedAt -> a
        // Same instant on two devices: any rule works as long as both sides pick the same one.
        else -> if (taskKey(b) > taskKey(a)) b else a
    }

    private fun metaKey(l: SyncList) = "${l.name}|${l.accent}|${l.daily}|${l.resetDay}"

    private fun taskKey(t: SyncTask) = "${t.done}|${t.title}|${t.url}|${t.completedAt}"

    private fun maxOfNullable(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> maxOf(a, b)
    }
}

private fun sha256(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}
