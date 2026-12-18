package io.shenread.core.contracts.repository

/** Notification flags only. A consumer fetches its current authorized page snapshot separately. */
interface LanEventsRepository {
    fun activate()
    fun deactivate()
    suspend fun poll(
        cursor: String?,
        topics: Set<String>,
        bookId: String? = null,
        waitMillis: Long = MAX_WAIT_MILLIS,
    ): LanEventBatch

    companion object {
        const val MAX_WAIT_MILLIS = 20_000L
    }
}

data class LanEventChange(val topic: String, val bookIds: Set<String> = emptySet())
data class LanEventBatch(val cursor: String, val reset: Boolean, val changes: List<LanEventChange>)

object LanEventTopics {
    const val BOOKS = "books"
    const val SOURCES = "sources"
    const val PROGRESS = "progress"
    const val NOTES = "notes"
    const val CONTENT = "content"
    val ALL = setOf(BOOKS, SOURCES, PROGRESS, NOTES, CONTENT)
}
