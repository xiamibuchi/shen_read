package io.shenread.core.model.book

/** No raw chapter index is copied between different book instances. */
enum class ShelfRestoreAction { ADD, KEEP, RESTORE_ORGANIZATION, MIGRATE, DELETE, SKIP }
enum class ShelfRestoreOperation { INSERT, UPDATE, DELETE, KEEP }

data class ShelfRestoreRow(
    val book: Book,
    val candidates: List<WorkCandidate>,
    val actions: Set<ShelfRestoreAction>,
    val defaultAction: ShelfRestoreAction,
    val reason: String,
    val groupName: String?,
    val hasLocalOriginal: Boolean,
    val operation: ShelfRestoreOperation = ShelfRestoreOperation.INSERT,
    val completed: Boolean = false,
    val defaultChoice: ShelfRestoreChoice? = null,
)

data class ShelfRestoreChoice(
    val bookId: BookId,
    val action: ShelfRestoreAction,
    val restoreGroup: Boolean = false,
    val restoreShelfState: Boolean = false,
    val targetBookId: BookId? = null,
)

data class ShelfRestorePlan(val token: String, val rows: List<ShelfRestoreRow>) {
    val hasConflicts: Boolean get() = rows.any { it.candidates.isNotEmpty() }
    fun defaults(): List<ShelfRestoreChoice> = rows.map {
        it.defaultChoice ?: ShelfRestoreChoice(it.book.id, it.defaultAction)
    }
}

/** A normal execution checkpoint, not a failed restore or a claimed rollback. */
class ShelfRestorePaused(val plan: ShelfRestorePlan) : Exception("已在提交边界暂停，可编辑剩余项")
