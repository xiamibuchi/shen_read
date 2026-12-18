package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.ReadingSessionRepository
import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ReadingSessionEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSession
import io.shenread.core.model.book.ReadingSessionMergeResult
import io.shenread.core.model.book.ReadingSessionStats
import io.shenread.core.model.book.ReadingSessionStatus
import io.shenread.core.model.book.workIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomReadingSessionRepository @Inject constructor(
    private val database: ShenReadDatabase,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val progressSync: io.shenread.core.data.sync.ProgressSyncJournal? = null,
) : ReadingSessionRepository {
    private val gson = Gson()

    override suspend fun start(bookId: BookId, deviceId: String, locator: ReadingLocator?): ReadingSession =
        withContext(io) {
            val book = requireNotNull(database.bookDao().getByUrl(bookId.value)) { "图书不存在" }.toBook()
            val now = System.currentTimeMillis()
            ReadingSession(
                id = UUID.randomUUID().toString(),
                bookId = bookId,
                workIdentityKey = workKey(book),
                deviceId = deviceId,
                startedAt = now,
                endedAt = null,
                durationMs = 0,
                startLocator = locator,
                endLocator = locator,
                sourceKey = locator?.sourceKey,
                status = ReadingSessionStatus.INTERRUPTED,
            ).also { database.readingSessionDao().upsert(it.toEntity()) }
        }

    override suspend fun finish(
        sessionId: String,
        endedAt: Long,
        locator: ReadingLocator?,
        status: String,
    ): ReadingSession = withContext(io) {
        val current = requireNotNull(database.readingSessionDao().get(sessionId)) { "阅读会话不存在" }.toModel()
        require(endedAt >= current.startedAt) { "阅读会话结束时间早于开始时间" }
        current.copy(
            endedAt = endedAt,
            durationMs = endedAt - current.startedAt,
            endLocator = locator ?: current.endLocator,
            status = runCatching { ReadingSessionStatus.valueOf(status) }.getOrDefault(ReadingSessionStatus.COMPLETED),
        ).also {
            database.readingSessionDao().upsert(it.toEntity())
            progressSync?.recordSession(it)
        }
    }

    override suspend fun sessions(bookId: BookId): List<ReadingSession> = withContext(io) {
        database.readingSessionDao().byBook(bookId.value).map { it.toModel() }
    }

    override suspend fun stats(bookId: BookId): ReadingSessionStats = withContext(io) {
        val values = database.readingSessionDao().byBook(bookId.value)
        ReadingSessionStats(
            sessionCount = values.size,
            totalDurationMs = values.sumOf { it.durationMs },
            firstReadAt = values.minOfOrNull { it.startedAt },
            lastReadAt = values.maxOfOrNull { it.endedAt ?: it.startedAt },
        )
    }

    override suspend fun delete(ids: Set<String>) = withContext(io) {
        if (ids.isNotEmpty()) database.readingSessionDao().delete(ids.toList())
    }

    override suspend fun mergeBookSessions(target: BookId, duplicate: BookId): ReadingSessionMergeResult =
        withContext(io) {
            database.withTransaction {
                val keep = requireNotNull(database.bookDao().getByUrl(target.value)).toBook()
                val remove = requireNotNull(database.bookDao().getByUrl(duplicate.value)).toBook()
                require(keep.workIdentity().match(remove.workIdentity()) != null) { "阅读会话不属于同一作品" }
                val targetSessions = database.readingSessionDao().byBook(
                    target.value,
                ).map { it.toModel() }
                val targetKeys = targetSessions.mapTo(mutableSetOf(), ::dedupeKey)
                val duplicateSessions = database.readingSessionDao().byBook(
                    duplicate.value,
                ).map { it.toModel() }
                val duplicateIds = mutableListOf<String>()
                var moved = 0
                var duplicates = 0
                duplicateSessions.forEach { session ->
                    if (!targetKeys.add(dedupeKey(session))) {
                        duplicateIds += session.id
                        duplicates++
                    } else {
                        database.readingSessionDao().upsert(session.copy(bookId = target).toEntity())
                        moved++
                    }
                }
                if (duplicateIds.isNotEmpty()) database.readingSessionDao().delete(duplicateIds)
                ReadingSessionMergeResult(
                    moved = moved,
                    duplicates = duplicates,
                    durationMs = database.readingSessionDao().duration(target.value),
                )
            }
        }

    private fun workKey(book: io.shenread.core.model.book.Book): String {
        val identity = book.workIdentity()
        return "${identity.type}:${identity.title}:${identity.author}"
    }

    private fun dedupeKey(session: ReadingSession): String = listOf(
        session.deviceId,
        session.startedAt,
        session.endedAt,
        session.durationMs,
        session.sourceKey,
    ).joinToString("|")

    private fun ReadingSession.toEntity() = ReadingSessionEntity(
        sessionId = id,
        bookId = bookId.value,
        workIdentityKey = workIdentityKey,
        deviceId = deviceId,
        startedAt = startedAt,
        endedAt = endedAt,
        durationMs = durationMs,
        startLocatorJson = startLocator?.let(gson::toJson),
        endLocatorJson = endLocator?.let(gson::toJson),
        sourceKey = sourceKey,
        status = status.name,
    )

    private fun ReadingSessionEntity.toModel() = ReadingSession(
        id = sessionId,
        bookId = BookId(bookId),
        workIdentityKey = workIdentityKey,
        deviceId = deviceId,
        startedAt = startedAt,
        endedAt = endedAt,
        durationMs = durationMs,
        startLocator = startLocatorJson?.let { gson.fromJson(it, ReadingLocator::class.java) },
        endLocator = endLocatorJson?.let { gson.fromJson(it, ReadingLocator::class.java) },
        sourceKey = sourceKey,
        status = runCatching { ReadingSessionStatus.valueOf(status) }.getOrDefault(ReadingSessionStatus.INTERRUPTED),
    )
}
