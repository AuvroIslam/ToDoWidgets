package com.simpletodo.data

/**
 * Stamps a local edit with the bookkeeping sync needs, by comparing the snapshot before and after.
 *
 * Doing it here, once, rather than in each repository method means no edit path can forget: a
 * task that changed in any way gets a fresh [Task.updatedAt], one that disappeared leaves a
 * tombstone, a list whose tasks were dragged gets a fresh [TodoList.orderUpdatedAt]. Sync then
 * settles every disagreement between devices by those stamps, one task at a time.
 */
object SyncStamps {

    fun stamp(before: TodoSnapshot, after: TodoSnapshot, now: Long): TodoSnapshot {
        val oldLists = before.lists.associateBy { it.id }
        val newIds = after.lists.mapTo(HashSet()) { it.id }

        val lists = after.lists.map { list ->
            val old = oldLists[list.id]
            when {
                old == null -> list.copy(
                    // Created, or brought back by undo: either way it is news to other devices.
                    updatedAt = now,
                    tasks = list.tasks.map { it.copy(updatedAt = now) },
                    deletedTasks = pruned(list.deletedTasks, now),
                )
                old === list -> list
                else -> stampList(old, list, now)
            }
        }

        var deletedLists = before.deletedLists - newIds
        for (old in before.lists) if (old.id !in newIds) deletedLists = deletedLists + (old.id to now)

        val oldOrder = before.lists.map { it.id }.filter { it in newIds }
        val newOrder = after.lists.map { it.id }.filter { it in oldLists }
        val listOrderUpdatedAt = if (oldOrder != newOrder) now else after.listOrderUpdatedAt

        return after.copy(
            lists = lists,
            deletedLists = pruned(deletedLists, now),
            listOrderUpdatedAt = listOrderUpdatedAt,
        )
    }

    private fun stampList(old: TodoList, list: TodoList, now: Long): TodoList {
        val oldTasks = old.tasks.associateBy { it.id }
        val newTaskIds = list.tasks.mapTo(HashSet()) { it.id }

        val tasks = list.tasks.map { task ->
            val previous = oldTasks[task.id]
            if (previous == null || previous.copy(updatedAt = 0L) != task.copy(updatedAt = 0L)) {
                task.copy(updatedAt = now)
            } else {
                task
            }
        }

        var deleted = list.deletedTasks - newTaskIds
        for (task in old.tasks) if (task.id !in newTaskIds) deleted = deleted + (task.id to now)

        val metaChanged = old.name != list.name || old.accent != list.accent ||
            old.resetsDaily != list.resetsDaily || old.lastResetDay != list.lastResetDay
        // Only a change in the *relative* order of tasks that were there before and still are counts
        // as a reorder. A task added at the top, or one deleted, is not one.
        val oldOrder = old.tasks.map { it.id }.filter { it in newTaskIds }
        val newOrder = list.tasks.map { it.id }.filter { it in oldTasks }

        return list.copy(
            tasks = tasks,
            deletedTasks = pruned(deleted, now),
            updatedAt = if (metaChanged) now else list.updatedAt,
            orderUpdatedAt = if (oldOrder != newOrder) now else list.orderUpdatedAt,
        )
    }

    fun pruned(stamps: Map<String, Long>, now: Long): Map<String, Long> {
        val cutoff = now - TodoLimits.TOMBSTONE_TTL_MS
        return if (stamps.values.all { it >= cutoff }) stamps else stamps.filterValues { it >= cutoff }
    }
}
