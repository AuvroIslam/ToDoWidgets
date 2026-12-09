package com.simpletodo.sync

import com.simpletodo.data.ACCENT_COUNT
import com.simpletodo.data.Task
import com.simpletodo.data.TodoLimits
import com.simpletodo.data.TodoList
import com.simpletodo.data.TodoSnapshot

/** Between the phone's own model ([TodoSnapshot]) and the cloud's ([SyncList]). */
object SyncMapping {

    fun toSync(list: TodoList): SyncList = SyncList(
        id = list.id,
        name = list.name,
        accent = list.accent,
        createdAt = list.createdAt,
        daily = list.resetsDaily,
        resetDay = list.lastResetDay,
        updatedAt = list.updatedAt,
        order = list.tasks.map { it.id },
        orderUpdatedAt = list.orderUpdatedAt,
        tasks = list.tasks.associate { task ->
            task.id to SyncTask(
                id = task.id,
                title = task.title,
                done = task.isDone,
                createdAt = task.createdAt,
                completedAt = task.completedAt,
                url = task.url,
                updatedAt = task.updatedAt,
            )
        },
        deletedTasks = list.deletedTasks,
    )

    /** Expects a live list that has been through [FirestoreCodec] (so already sanitised). */
    fun toLocal(list: SyncList): TodoList {
        val tasks = SyncMerge.orderOf(list.order, list.tasks)
            .mapNotNull { list.tasks[it] }
            .take(TodoLimits.MAX_TASKS_PER_LIST)
            .map { t ->
                Task(
                    id = t.id,
                    title = t.title,
                    isDone = t.done,
                    createdAt = t.createdAt,
                    completedAt = if (t.done) t.completedAt ?: t.updatedAt else null,
                    url = t.url,
                    updatedAt = t.updatedAt,
                )
            }
        return TodoList(
            id = list.id,
            name = list.name,
            accent = list.accent.mod(ACCENT_COUNT),
            createdAt = list.createdAt,
            tasks = tasks,
            resetsDaily = list.daily,
            lastResetDay = if (list.daily) list.resetDay else 0L,
            updatedAt = list.updatedAt,
            orderUpdatedAt = list.orderUpdatedAt,
            deletedTasks = list.deletedTasks,
        )
    }

    /** Every list this phone knows about, deleted ones included, as the cloud would hold it. */
    fun syncLists(snapshot: TodoSnapshot): Map<String, SyncList> {
        val out = LinkedHashMap<String, SyncList>()
        for (list in snapshot.lists) out[list.id] = toSync(list)
        for ((id, at) in snapshot.deletedLists) if (id !in out) out[id] = SyncList.tombstone(id, at)
        return out
    }

    /**
     * What this phone would hold after taking [list] as it is in the cloud. Recorded after each
     * sync: a list whose current state no longer matches it has been edited here since, and is
     * due to be pushed.
     */
    fun syncedFingerprint(list: SyncList): String =
        if (list.isDeleted) list.fingerprint() else toSync(toLocal(list)).fingerprint()

    /**
     * Takes the lists sync settled on into [current].
     *
     * Each one is merged once more with this phone's copy as it is *now*, inside the write, so a
     * task ticked on a widget while sync was on the network survives. Widgets bound to a list that
     * turned out to be deleted are unbound, as a local delete would.
     */
    fun apply(
        current: TodoSnapshot,
        merged: Collection<SyncList>,
        listOrder: SyncRoot?,
        now: Long,
    ): TodoSnapshot {
        if (merged.isEmpty() && listOrder == null) return current
        val local = syncLists(current)
        val lists = current.lists.toMutableList()
        val deletedLists = current.deletedLists.toMutableMap()
        var bindings = current.widgetBindings
        val cutoff = now - TodoLimits.TOMBSTONE_TTL_MS

        for (incoming in merged) {
            val result = SyncMerge.merge(local[incoming.id], incoming, now) ?: continue
            val index = lists.indexOfFirst { it.id == result.id }
            if (result.isDeleted) {
                if (index >= 0) lists.removeAt(index)
                bindings = bindings.filterValues { it != result.id }
                if (result.deletedAt!! >= cutoff) deletedLists[result.id] = result.deletedAt
            } else {
                val list = toLocal(result)
                deletedLists.remove(result.id)
                when {
                    index >= 0 -> lists[index] = list
                    lists.size < TodoLimits.MAX_LISTS -> lists += list
                }
            }
        }

        var listOrderUpdatedAt = current.listOrderUpdatedAt
        if (listOrder != null) {
            val position = listOrder.listOrder.withIndex().associate { it.value to it.index }
            // Stable: lists the order does not mention stay where they were, after the ones it does.
            lists.sortWith(compareBy { position[it.id] ?: Int.MAX_VALUE })
            listOrderUpdatedAt = maxOf(listOrderUpdatedAt, listOrder.listOrderUpdatedAt)
        }

        return current.copy(
            lists = lists,
            deletedLists = deletedLists,
            widgetBindings = bindings,
            listOrderUpdatedAt = listOrderUpdatedAt,
        )
    }

    /**
     * Signing in on a phone that only has the untouched "Personal" list every install starts with,
     * to an account that already has lists, should not leave a second, empty "Personal" behind.
     * That starter list is dropped — without a tombstone, since the cloud never knew it — and any
     * widget showing it moves to the account's first list.
     *
     * @return the id of that starter list, or null when this phone has anything more than it.
     */
    fun untouchedSeed(snapshot: TodoSnapshot): String? {
        val only = snapshot.lists.singleOrNull() ?: return null
        val untouched = only.name == "Personal" && only.tasks.isEmpty() &&
            only.deletedTasks.isEmpty() && !only.resetsDaily && snapshot.deletedLists.isEmpty()
        return only.id.takeIf { untouched }
    }

    /**
     * Drops [seedId] if it is still the untouched starter list, moving its widgets to [rebindTo].
     * Run in the same write that brings the account's lists in, so a widget is never left pointing
     * at a list that is not there yet.
     */
    fun dropUntouchedSeed(current: TodoSnapshot, seedId: String, rebindTo: String): TodoSnapshot {
        if (untouchedSeed(current) != seedId) return current
        return current.copy(
            lists = current.lists.filterNot { it.id == seedId },
            widgetBindings = current.widgetBindings.mapValues { (_, listId) ->
                if (listId == seedId) rebindTo else listId
            },
        )
    }
}
