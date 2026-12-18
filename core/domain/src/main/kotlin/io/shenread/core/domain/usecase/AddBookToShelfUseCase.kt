package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.*
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SearchResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Search, discovery, details and the reader all make the same explicit shelf decision. */
@Singleton
class AddBookToShelfUseCase @Inject constructor(
    private val books: BookRepository,
    private val intake: BookIntakeCoordinator,
    private val changeSource: ChangeBookSourceUseCase,
) {
    private val lock = Mutex()

    suspend operator fun invoke(book: Book, interactive: Boolean = true): BookId {
        if (interactive) return lock.withLock { add(book, interactive = true) }
        if (!lock.tryLock()) throw io.shenread.core.contracts.repository.BookIntakeNeedsDecision()
        return try {
            add(book, interactive = false)
        } finally {
            lock.unlock()
        }
    }

    private suspend fun add(book: Book, interactive: Boolean): BookId {
        if (!book.isLocal) {
            books.findBySource(book.origin, book.sourceBookUrl)?.let { existing ->
                require(existing.type == book.type) { "此来源已有不同类型的实例，请打开已有书核对" }
                books.restoreToShelf(existing.id)
                return existing.id
            }
        }
        val records = books.observeReadingRecords().first()
        val current = records.firstOrNull { it.id == book.id }
        if (current?.onShelf == true && !current.archived) {
            books.restoreToShelf(book.id)
            return book.id
        }
        val candidates = book.workCandidates(records).filter { it.book.id != book.id }
        val targets = candidates.filter { !it.book.isLocal && it.book.type == book.type }.map { it.book.id }.toSet()
            .takeIf { !book.isLocal && books.getBook(book.id) == null }.orEmpty()
        val snapshots = candidates.associate { it.book.id to books.getBook(it.book.id) }
        val sameSource = snapshots.values.filterNotNull().firstOrNull {
            !it.isLocal && it.origin == book.origin && it.sourceBookUrl == book.sourceBookUrl
        }
        if (sameSource != null) {
            books.restoreToShelf(sameSource.id)
            return sameSource.id
        }
        if (!interactive &&
            candidates.isNotEmpty()
        ) {
            throw io.shenread.core.contracts.repository.BookIntakeNeedsDecision()
        }
        val choice = intake.choose(book, candidates, targets)
        val id = if (choice.action == BookIntakeAction.MIGRATE) {
            val target = requireNotNull(choice.target)
            val expected = candidates.first { it.book.id == target }.book
            val latest = requireNotNull(books.getBook(target)) { "目标图书已不存在，请重新选择" }
            require(latest.workIdentity() == expected.workIdentity()) { "目标图书信息已变化，请重新选择" }
            changeSource(
                target,
                SearchHit(
                    SearchResult(
                        book.name,
                        book.author,
                        book.sourceBookUrl,
                        book.coverUrl,
                        book.intro,
                        type = book.type,
                    ),
                    book.origin,
                    book.origin,
                    book.type.sourceValue,
                ),
            )
        } else {
            // saveForReading preserves an existing instance and its independent reading data.
            if (choice.carry == BookCarryOptions()) {
                books.saveForReading(book)
            } else {
                val source = requireNotNull(snapshots[choice.target]) { "携带来源已不存在" }
                books.saveForReadingWithCarry(book, source, choice.carry)
            }
        }
        books.restoreToShelf(id)
        return id
    }
}
