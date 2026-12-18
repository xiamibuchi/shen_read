package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.first
import javax.inject.Inject

class PlanDuplicateBooksUseCase @Inject constructor(private val books: BookRepository) {
    suspend operator fun invoke(): BookCleanupPlan {
        val records = books.observeReadingRecords().first()
        val groups = records.groupBy { it.workIdentity() }
            .filter { (_, values) -> values.size > 1 }
            .map { (identity, values) ->
                DuplicateBookGroup(identity, values.sortedByDescending { it.lastReadAt ?: 0L })
            }
        val duplicateIds = groups.flatMap { it.candidates }.map { it.id }.toSet()
        val temporary = records.filter { it.origin == IMPORTED_LIST_ORIGIN && it.id !in duplicateIds }
        return BookCleanupPlan(groups, temporary)
    }

    suspend fun delete(ids: Set<BookId>) {
        ids.forEach { books.remove(it) }
    }

    suspend fun merge(target: BookId, duplicates: Set<BookId>): List<DuplicateMergeResult> =
        duplicates.filter { it != target }.map { books.mergeDuplicate(target, it) }

    private companion object {
        const val IMPORTED_LIST_ORIGIN = "imported-list"
    }
}
