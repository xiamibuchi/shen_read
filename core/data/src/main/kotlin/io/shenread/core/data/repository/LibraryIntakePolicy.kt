package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first

internal data class LibraryIntakeDecision(
    val preview: LocalPublicationPreview,
    val from: Book? = null,
    val carry: BookCarryOptions = BookCarryOptions(),
)

/** Workers produce a waiting task; only a foreground caller supplies a chooser. */
internal class LibraryIntakePolicy(
    private val publications: ManagedLocalPublicationRepository,
    private val books: BookRepository,
) {
    suspend fun decide(preview: LocalPublicationPreview, choose: BookIntakeChooser?): LibraryIntakeDecision? {
        val book = publications.inspectImport(preview)
        if (books.getBook(book.id) != null) return LibraryIntakeDecision(preview)
        val candidates = book.workCandidates(books.observeReadingRecords().first())
        if (candidates.isEmpty()) return LibraryIntakeDecision(preview)
        if (choose == null) return null
        val targets = candidates.filter { publications.canReplace(preview, it.book.id) }.map { it.book.id }.toSet()
        val snapshots = candidates.associate { it.book.id to books.getBook(it.book.id) }
        val choice = choose(book, candidates, targets)
        val source = choice.target?.let { requireNotNull(snapshots[it]) { "所选候选已不存在，请重新预览" } }
        return when (choice.action) {
            BookIntakeAction.MIGRATE -> {
                require(choice.target in targets) { "所选原件格式无法迁移" }
                LibraryIntakeDecision(publications.selectReplacement(preview, requireNotNull(choice.target), source))
            }

            BookIntakeAction.COEXIST -> LibraryIntakeDecision(preview, source, choice.carry)

            else -> throw kotlinx.coroutines.CancellationException("保留待处理导入")
        }
    }
}
