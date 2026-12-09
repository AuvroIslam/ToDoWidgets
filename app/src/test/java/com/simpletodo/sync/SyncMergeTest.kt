package com.simpletodo.sync

import androidx.datastore.core.DataStore
import com.simpletodo.data.Task
import com.simpletodo.data.TodoJson
import com.simpletodo.data.TodoLimits
import com.simpletodo.data.TodoList
import com.simpletodo.data.TodoRepository
import com.simpletodo.data.TodoSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class MemoryStore(initial: TodoSnapshot) : DataStore<TodoSnapshot> {
    val state = MutableStateFlow(initial)
    override val data: Flow<TodoSnapshot> = state
    override suspend fun updateData(transform: suspend (t: TodoSnapshot) -> TodoSnapshot): TodoSnapshot {
        state.value = transform(state.value)
        return state.value
    }
}

class SyncMergeTest {

    private var clock = 1_000L
    private var nextId = 0

    private fun repository(vararg lists: TodoList) = TodoRepository(
        store = MemoryStore(TodoSnapshot(lists = lists.toList(), revision = 1)),
        now = { clock },
        newId = { "id${nextId++}" },
    )

    private fun task(id: String, title: String = id, updatedAt: Long = 10L, createdAt: Long = 1L, done: Boolean = false) =
        SyncTask(id, title, done, createdAt, if (done) updatedAt else null, null, updatedAt)

    private fun list(
        vararg tasks: SyncTask,
        id: String = "L",
        name: String = "List",
        updatedAt: Long = 1L,
        order: List<String> = tasks.map { it.id },
        orderUpdatedAt: Long = 0L,
        deleted: Map<String, Long> = emptyMap(),
    ) = SyncList(
        id = id, name = name, accent = 0, createdAt = 1L, daily = false, resetDay = 0L,
        updatedAt = updatedAt, order = order, orderUpdatedAt = orderUpdatedAt,
        tasks = tasks.associateBy { it.id }, deletedTasks = deleted,
    )

    private val now = 100_000L

    // ------------------------------------------------------------ stamping

    @Test
    fun localEditsAreStampedOnlyWhereTheyHappen() = runTest {
        val repo = repository(TodoList("L", "List", tasks = listOf(Task("a", "A"), Task("b", "B"))))
        clock = 5_000L
        repo.toggleTask("L", "a")
        val list = repo.current().lists.single()
        assertEquals(5_000L, list.tasks.first { it.id == "a" }.updatedAt)
        assertEquals(0L, list.tasks.first { it.id == "b" }.updatedAt)
        assertEquals(0L, list.updatedAt)
        assertEquals(0L, list.orderUpdatedAt)
    }

    @Test
    fun deletingATaskLeavesATombstoneAndUndoClearsIt() = runTest {
        val repo = repository(TodoList("L", "List", tasks = listOf(Task("a", "A"))))
        clock = 2_000L
        repo.deleteTask("L", "a")
        assertEquals(mapOf("a" to 2_000L), repo.current().lists.single().deletedTasks)
        clock = 3_000L
        repo.restoreTask("L", Task("a", "A"), 0)
        val list = repo.current().lists.single()
        assertTrue(list.deletedTasks.isEmpty())
        assertEquals(3_000L, list.tasks.single().updatedAt)
    }

    @Test
    fun addingATaskIsNotAReorderButDraggingIs() = runTest {
        val repo = repository(TodoList("L", "List", tasks = listOf(Task("a", "A"), Task("b", "B"))))
        clock = 2_000L
        repo.addTask("L", "C")
        assertEquals(0L, repo.current().lists.single().orderUpdatedAt)
        clock = 3_000L
        repo.moveActiveTask("L", 1, 2)
        assertEquals(3_000L, repo.current().lists.single().orderUpdatedAt)
    }

    @Test
    fun renamingAndDeletingListsAreStamped() = runTest {
        val repo = repository(TodoList("L", "List"), TodoList("M", "Other"))
        clock = 2_000L
        repo.renameList("L", "Renamed")
        assertEquals(2_000L, repo.current().listById("L")!!.updatedAt)
        clock = 3_000L
        repo.deleteList("M")
        assertEquals(mapOf("M" to 3_000L), repo.current().deletedLists)
        clock = 4_000L
        repo.moveList(0, 0) // no-op
        assertEquals(0L, repo.current().listOrderUpdatedAt)
    }

    @Test
    fun syncWritesAreNotStampedAndDoNotCountAsLocalEdits() = runTest {
        val repo = repository(TodoList("L", "List", tasks = listOf(Task("a", "A", updatedAt = 7L))))
        clock = 9_000L
        repo.applySync { s -> s.copy(lists = s.lists.map { it.copy(name = "From PC") }) }
        val list = repo.current().lists.single()
        assertEquals("From PC", list.name)
        assertEquals(0L, list.updatedAt)
    }

    @Test
    fun syncFieldsSurviveTheFileRoundTrip() {
        val snapshot = TodoSnapshot(
            lists = listOf(
                TodoList(
                    "L", "List", updatedAt = 5L, orderUpdatedAt = 6L, deletedTasks = mapOf("x" to 7L),
                    tasks = listOf(Task("a", "A", createdAt = 1L, updatedAt = 8L)),
                ),
            ),
            deletedLists = mapOf("M" to 9L),
            listOrderUpdatedAt = 10L,
            revision = 3,
        )
        assertEquals(snapshot, TodoJson.decode(TodoJson.encode(snapshot)))
    }

    @Test
    fun filesFromBeforeSyncReadWithSensibleStamps() {
        val old = """{"v":1,"rev":2,"lists":[{"id":"L","name":"N","accent":0,"createdAt":4,""" +
            """"tasks":[{"id":"a","title":"A","done":false,"createdAt":3}]}],"widgets":{}}"""
        val list = TodoJson.decode(old).lists.single()
        assertEquals(4L, list.updatedAt)
        assertEquals(3L, list.tasks.single().updatedAt)
        assertTrue(list.deletedTasks.isEmpty())
    }

    // --------------------------------------------------------------- merge

    @Test
    fun editsToDifferentTasksOnTwoDevicesAreBothKept() {
        val phone = list(task("a", "A ticked", updatedAt = 50, done = true), task("b"))
        val pc = list(task("a"), task("b", "B renamed", updatedAt = 60))
        val merged = SyncMerge.merge(phone, pc, now)!!
        assertTrue(merged.tasks.getValue("a").done)
        assertEquals("B renamed", merged.tasks.getValue("b").title)
    }

    @Test
    fun theLaterEditToTheSameTaskWins() {
        val merged = SyncMerge.merge(list(task("a", "old", updatedAt = 20)), list(task("a", "new", updatedAt = 30)), now)!!
        assertEquals("new", merged.tasks.getValue("a").title)
    }

    @Test
    fun aDeleteBeatsAnOlderEditButNotANewerOne() {
        val deletedAtForty = list(deleted = mapOf("a" to 40L))
        assertNull(SyncMerge.merge(deletedAtForty, list(task("a", updatedAt = 30)), now)!!.tasks["a"])
        val resurrected = SyncMerge.merge(deletedAtForty, list(task("a", updatedAt = 50)), now)!!
        assertNotNull(resurrected.tasks["a"])
        assertFalse("a" in resurrected.deletedTasks)
    }

    @Test
    fun aTaskAddedElsewhereGoesOnTopEvenWhenTheOtherOrderWins() {
        val phone = list(task("a"), task("b"), order = listOf("b", "a"), orderUpdatedAt = 90)
        val pc = list(task("a"), task("b"), task("c", createdAt = 70))
        assertEquals(listOf("c", "b", "a"), SyncMerge.merge(phone, pc, now)!!.order)
    }

    @Test
    fun mergeIsSettled_mergingTheResultAgainChangesNothing() {
        val phone = list(task("a", updatedAt = 50, done = true), task("b"), order = listOf("b", "a", "ghost"), deleted = mapOf("z" to 5L))
        val pc = list(task("a"), task("c", createdAt = 70), name = "Renamed", updatedAt = 80, deleted = mapOf("b" to 1L))
        val once = SyncMerge.merge(phone, pc, now)!!
        assertEquals(once, SyncMerge.merge(once, once, now))
        assertEquals(once, SyncMerge.merge(phone, once, now))
        assertEquals(once, SyncMerge.merge(once, pc, now))
        // And both devices land on the same thing whichever way round they merge.
        assertEquals(once, SyncMerge.merge(pc, phone, now))
    }

    @Test
    fun aDeletedListStaysDeletedUnlessEditedAfterwards() {
        val tomb = SyncList.tombstone("L", 500L)
        assertTrue(SyncMerge.merge(tomb, list(task("a", updatedAt = 400)), now)!!.isDeleted)
        assertFalse(SyncMerge.merge(tomb, list(task("a", updatedAt = 600)), now)!!.isDeleted)
    }

    @Test
    fun expiredTombstonesAreForgotten() {
        val old = list(deleted = mapOf("a" to 1L))
        val later = 1L + TodoLimits.TOMBSTONE_TTL_MS + 1
        assertTrue(SyncMerge.merge(old, null, later)!!.deletedTasks.isEmpty())
    }

    @Test
    fun listOrderKeepsListsThisDeviceHasNotSeenYet() {
        val root = SyncMerge.mergeRoot(
            local = SyncRoot(listOf("a", "b"), 10),
            remote = SyncRoot(listOf("b", "new", "a", "gone"), 20),
            live = mapOf("a" to 1L, "b" to 2L, "c" to 3L),
            deleted = setOf("gone"),
        )
        assertEquals(listOf("b", "new", "a", "c"), root.listOrder)
    }

    // ------------------------------------------------------------- mapping

    @Test
    fun aSyncedListRoundTripsThroughThePhoneUnchanged() {
        val synced = SyncMerge.merge(list(task("a", done = true, updatedAt = 30), task("b"), deleted = mapOf("z" to now)), null, now)!!
        assertEquals(synced, SyncMapping.toSync(SyncMapping.toLocal(synced)))
        assertEquals(synced.fingerprint(), SyncMapping.syncedFingerprint(synced))
    }

    @Test
    fun applyingKeepsATickMadeHereWhileSyncWasOnTheNetwork() {
        val before = TodoSnapshot(lists = listOf(TodoList("L", "List", tasks = listOf(Task("a", "A", updatedAt = 10)))))
        val fromCloud = list(task("a", "A", updatedAt = 10), task("b", "From PC", updatedAt = 20))
        // Meanwhile, on this phone:
        val tickedHere = before.copy(
            lists = listOf(before.lists[0].copy(tasks = listOf(Task("a", "A", isDone = true, completedAt = 30, updatedAt = 30)))),
        )
        val after = SyncMapping.apply(tickedHere, listOf(fromCloud), null, now).lists.single()
        assertTrue(after.tasks.first { it.id == "a" }.isDone)
        assertEquals("From PC", after.tasks.first { it.id == "b" }.title)
    }

    @Test
    fun aListDeletedElsewhereUnbindsItsWidgets() {
        val before = TodoSnapshot(lists = listOf(TodoList("L", "List")), widgetBindings = mapOf(7 to "L"))
        val after = SyncMapping.apply(before, listOf(SyncList.tombstone("L", now)), null, now)
        assertTrue(after.lists.isEmpty())
        assertTrue(after.widgetBindings.isEmpty())
        assertEquals(mapOf("L" to now), after.deletedLists)
    }

    @Test
    fun theUntouchedStarterListMakesWayForTheAccountsLists() {
        val fresh = TodoSnapshot(lists = listOf(TodoList("seed", "Personal")), widgetBindings = mapOf(3 to "seed"))
        assertEquals("seed", SyncMapping.untouchedSeed(fresh))
        val dropped = SyncMapping.dropUntouchedSeed(fresh, "seed", "cloud")
        assertTrue(dropped.lists.isEmpty())
        assertEquals(mapOf(3 to "cloud"), dropped.widgetBindings)

        val used = TodoSnapshot(lists = listOf(TodoList("seed", "Personal", tasks = listOf(Task("a", "A")))))
        assertNull(SyncMapping.untouchedSeed(used))
    }
}
