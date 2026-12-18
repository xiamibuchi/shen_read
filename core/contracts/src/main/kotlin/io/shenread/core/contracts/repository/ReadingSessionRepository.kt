package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSession
import io.shenread.core.model.book.ReadingSessionMergeResult
import io.shenread.core.model.book.ReadingSessionStats

interface ReadingSessionRepository {
    suspend fun start(bookId: BookId, deviceId: String, locator: ReadingLocator? = null): ReadingSession

    suspend fun finish(
        sessionId: String,
        endedAt: Long,
        locator: ReadingLocator? = null,
        status: String = "COMPLETED",
    ): ReadingSession

    suspend fun sessions(bookId: BookId): List<ReadingSession>
    suspend fun stats(bookId: BookId): ReadingSessionStats
    suspend fun delete(ids: Set<String>)
    suspend fun mergeBookSessions(target: BookId, duplicate: BookId): ReadingSessionMergeResult
}
