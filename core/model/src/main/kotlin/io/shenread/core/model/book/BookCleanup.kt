package io.shenread.core.model.book

data class DuplicateBookGroup(
    val identity: WorkIdentity,
    val candidates: List<BookSummary>,
    val suggestedDelete: Set<BookId> = candidates.filter { !it.onShelf || it.archived }.map { it.id }.toSet(),
)

val DuplicateBookGroup.suggestedPrimary: BookId
    get() = candidates.firstOrNull { it.onShelf && !it.archived }?.id
        ?: candidates.maxByOrNull { it.lastReadAt ?: 0L }?.id
        ?: candidates.first().id

data class DuplicateMergeResult(
    val target: BookId,
    val merged: BookId,
    val bookmarks: Int = 0,
    val highlights: Int = 0,
    val progressMoved: Boolean = false,
    val sessionsMoved: Int = 0,
    val sessionDuplicates: Int = 0,
    val durationMs: Long = 0,
)

data class BookCleanupPlan(val groups: List<DuplicateBookGroup>, val temporary: List<BookSummary> = emptyList()) {
    val deletableCount: Int get() = groups.sumOf { it.suggestedDelete.size } +
        temporary.count { !it.onShelf || it.archived }
}
