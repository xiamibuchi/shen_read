package io.shenread.core.model.book

enum class ReadingSessionStatus { COMPLETED, INTERRUPTED, RECOVERED }

data class ReadingSession(
    val id: String,
    val bookId: BookId,
    val workIdentityKey: String,
    val deviceId: String,
    val startedAt: Long,
    val endedAt: Long?,
    val durationMs: Long,
    val startLocator: ReadingLocator? = null,
    val endLocator: ReadingLocator? = null,
    val sourceKey: String? = null,
    val status: ReadingSessionStatus = ReadingSessionStatus.COMPLETED,
)

data class ReadingSessionStats(
    val sessionCount: Int,
    val totalDurationMs: Long,
    val firstReadAt: Long?,
    val lastReadAt: Long?,
)

data class ReadingSessionMergeResult(val moved: Int, val duplicates: Int, val durationMs: Long)
