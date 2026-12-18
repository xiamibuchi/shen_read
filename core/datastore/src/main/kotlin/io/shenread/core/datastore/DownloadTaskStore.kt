package io.shenread.core.datastore

import io.shenread.core.database.dao.DownloadTaskDao
import io.shenread.core.database.entity.DownloadTaskEntity
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

data class StoppedDownload(
    val id: String,
    val paused: Boolean,
    val completed: Int,
    val total: Int,
    val failed: Int,
    val bookUrl: String = "",
    val concurrency: Int = 0,
    val startedAt: Long = 0,
    val state: String = if (paused) "PAUSED" else "CANCELLED",
    val addedAt: Long = startedAt,
)

/** Chapter intent/history and file/media tasks now share the same Room download record table. */
@Singleton
class DownloadTaskStore @Inject constructor(private val records: DownloadTaskDao) {
    private val mutex = Mutex()
    val history = records.chapterRecords().map { rows ->
        rows.mapNotNull { it.chapterSnapshot?.let(::decode) }
            .associateBy { it.id }
    }.distinctUntilChanged()
    val stopped = history.map { all ->
        all.filterValues { it.state in setOf("PAUSED", "CANCELLED") }
    }.distinctUntilChanged()
    val deletedIds = records.chapterRecords().map { rows ->
        rows.filter { it.state == "DELETED" }.map { it.identity.removePrefix("chapter-deleted:") }.toSet()
    }.distinctUntilChanged()

    suspend fun save(task: StoppedDownload) = mutex.withLock { persist(task) }

    suspend fun delete(bookUrl: String, ids: Set<String>) = mutex.withLock {
        ids.forEach { id ->
            records.insert(
                DownloadTaskEntity(
                    identity = "chapter-deleted:$id",
                    bookId = bookUrl,
                    chapterIndex = null,
                    title = "",
                    url = "",
                    fileName = "",
                    kind = "CHAPTER",
                    state = "DELETED",
                ),
            )
        }
        val row = records.byIdentity("chapter:$bookUrl")
        if (row != null && row.chapterSnapshot?.let(::decode)?.id in ids) records.delete(row.id)
    }

    suspend fun record(tasks: List<StoppedDownload>) = mutex.withLock {
        tasks.forEach { task ->
            val row = records.byIdentity("chapter:" + task.bookUrl)
            val previous = row?.chapterSnapshot?.let(::decode)
            // Flow collectors can report a pre-cancel pause snapshot after an explicit save.
            // Only explicit save changes manual intent; a completed worker may still win a stop race.
            val protected = previous?.id == task.id && when (previous.state) {
                "PAUSED", "CANCELLED" -> task.state !in setOf("COMPLETED", "FAILED")
                "COMPLETED", "FAILED" -> true
                else -> false
            }
            if (!protected && (previous == null || previous.startedAt <= task.startedAt)) persist(task)
        }
    }

    private suspend fun persist(task: StoppedDownload) {
        if (records.byIdentity("chapter-deleted:${task.id}") != null) return
        val identity = "chapter:" + task.bookUrl
        val existing = records.byIdentity(identity)
        val json = JSONObject().apply {
            put("id", task.id)
            put("paused", task.paused)
            put("completed", task.completed)
            put("total", task.total)
            put("failed", task.failed)
            put("bookUrl", task.bookUrl)
            put("concurrency", task.concurrency)
            put("startedAt", task.startedAt)
            put("state", task.state)
            put("addedAt", task.addedAt)
        }.toString()
        if (existing?.chapterSnapshot == json) return
        if (existing != null) {
            records.chapterSnapshot(existing.id, json, task.state, task.addedAt)
        } else {
            records.insert(
                DownloadTaskEntity(
                    identity = identity, bookId = task.bookUrl, chapterIndex = null,
                    title = task.bookUrl, url = "", fileName = "", kind = "CHAPTER", state = task.state,
                    createdAt = task.addedAt, chapterSnapshot = json,
                ),
            )
        }
    }

    private fun decode(raw: String): StoppedDownload? = runCatching {
        val json = JSONObject(raw)
        StoppedDownload(
            json.getString("id"), json.getBoolean("paused"), json.getInt("completed"), json.getInt("total"),
            json.getInt("failed"), json.getString("bookUrl"), json.getInt("concurrency"), json.getLong("startedAt"),
            json.getString("state"), json.optLong("addedAt", json.getLong("startedAt")),
        )
    }.getOrNull()
}
