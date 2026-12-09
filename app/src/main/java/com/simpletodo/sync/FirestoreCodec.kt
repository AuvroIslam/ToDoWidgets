package com.simpletodo.sync

import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.simpletodo.data.ACCENT_COUNT
import com.simpletodo.data.TaskLinks
import com.simpletodo.data.TodoJson

/**
 * Firestore documents <-> [SyncList] / [SyncRoot].
 *
 * Layout (all under `users/{uid}`):
 * - the user document itself: `listOrder`, `listOrderUpdatedAt`
 * - `lists/{listId}`: one per list, tasks in a map keyed by task id
 * - `devices/{pcUid}`: PCs this account has linked; see [DeviceLinks]
 *
 * Decoding treats the cloud as untrusted input, the same as a shared-in link: anything malformed is
 * dropped and everything kept is passed through the app's own sanitisers, because it ends up drawn
 * on the home screen.
 */
object FirestoreCodec {

    const val SCHEMA = 1L
    const val SERVER_UPDATED = "serverUpdatedAt"
    private const val MAX_ID = 64

    fun encodeList(list: SyncList): Map<String, Any?> {
        if (list.deletedAt != null) {
            return mapOf(
                "schema" to SCHEMA,
                "deletedAt" to list.deletedAt,
                "updatedAt" to list.updatedAt,
                SERVER_UPDATED to FieldValue.serverTimestamp(),
            )
        }
        return mapOf(
            "schema" to SCHEMA,
            "name" to list.name,
            "accent" to list.accent.toLong(),
            "createdAt" to list.createdAt,
            "daily" to list.daily,
            "resetDay" to list.resetDay,
            "updatedAt" to list.updatedAt,
            "order" to list.order,
            "orderUpdatedAt" to list.orderUpdatedAt,
            "tasks" to list.tasks.mapValues { (_, t) ->
                buildMap {
                    put("title", t.title)
                    put("done", t.done)
                    put("createdAt", t.createdAt)
                    if (t.completedAt != null) put("completedAt", t.completedAt)
                    if (t.url != null) put("url", t.url)
                    put("updatedAt", t.updatedAt)
                }
            },
            "deletedTasks" to list.deletedTasks,
            SERVER_UPDATED to FieldValue.serverTimestamp(),
        )
    }

    fun decodeList(id: String, data: Map<String, Any?>?): SyncList? {
        if (data == null || !validId(id)) return null
        val deletedAt = long(data["deletedAt"])
        if (deletedAt != null && deletedAt > 0) return SyncList.tombstone(id, deletedAt)

        val tasks = LinkedHashMap<String, SyncTask>()
        (data["tasks"] as? Map<*, *>)?.forEach { (key, value) ->
            val taskId = key as? String ?: return@forEach
            val t = value as? Map<*, *> ?: return@forEach
            if (!validId(taskId)) return@forEach
            val title = TodoJson.sanitizeTaskTitle(t["title"] as? String)
            // A task with no title is a fragment, e.g. a late field update on a task deleted here.
            if (title.isEmpty()) return@forEach
            val createdAt = long(t["createdAt"]) ?: 0L
            tasks[taskId] = SyncTask(
                id = taskId,
                title = title,
                done = t["done"] as? Boolean ?: false,
                createdAt = createdAt,
                completedAt = long(t["completedAt"]),
                url = TaskLinks.sanitize(t["url"] as? String),
                updatedAt = long(t["updatedAt"]) ?: createdAt,
            )
        }
        val deletedTasks = LinkedHashMap<String, Long>()
        (data["deletedTasks"] as? Map<*, *>)?.forEach { (key, value) ->
            val taskId = key as? String ?: return@forEach
            val at = long(value) ?: return@forEach
            if (validId(taskId) && at > 0) deletedTasks[taskId] = at
        }
        val createdAt = long(data["createdAt"]) ?: 0L
        return SyncList(
            id = id,
            name = TodoJson.sanitizeListName(data["name"] as? String),
            accent = (long(data["accent"]) ?: 0L).toInt().mod(ACCENT_COUNT),
            createdAt = createdAt,
            daily = data["daily"] as? Boolean ?: false,
            resetDay = long(data["resetDay"]) ?: 0L,
            updatedAt = long(data["updatedAt"]) ?: createdAt,
            order = (data["order"] as? List<*>)?.filterIsInstance<String>().orEmpty(),
            orderUpdatedAt = long(data["orderUpdatedAt"]) ?: 0L,
            tasks = tasks,
            deletedTasks = deletedTasks,
        )
    }

    fun encodeRoot(root: SyncRoot): Map<String, Any?> = mapOf(
        "schema" to SCHEMA,
        "listOrder" to root.listOrder,
        "listOrderUpdatedAt" to root.listOrderUpdatedAt,
        SERVER_UPDATED to FieldValue.serverTimestamp(),
    )

    fun decodeRoot(data: Map<String, Any?>?): SyncRoot? {
        if (data == null) return null
        return SyncRoot(
            listOrder = (data["listOrder"] as? List<*>)?.filterIsInstance<String>()?.filter(::validId).orEmpty(),
            listOrderUpdatedAt = long(data["listOrderUpdatedAt"]) ?: 0L,
        )
    }

    /** The server's commit time of a document, in epoch millis; 0 when it has none. */
    fun serverUpdatedMillis(data: Map<String, Any?>?): Long =
        (data?.get(SERVER_UPDATED) as? Timestamp)?.toDate()?.time ?: 0L

    private fun validId(id: String) = id.isNotBlank() && id.length <= MAX_ID && '/' !in id

    /** Firestore hands back whole numbers as Long, but a number written from JS may be a Double. */
    private fun long(value: Any?): Long? = (value as? Number)?.toLong()
}
