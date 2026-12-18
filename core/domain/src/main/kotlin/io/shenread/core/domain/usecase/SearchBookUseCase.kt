package io.shenread.core.domain.usecase

import io.shenread.core.common.di.DefaultDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSearchContentRepository
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.inject.Inject

/** Cached/local visible-text search. Missing chapters are never fetched by this use case. */
@Suppress("TooGenericExceptionCaught") // Search/validation UI boundary; cancellation is never converted to an error.
class SearchBookUseCase @Inject constructor(
    private val contents: BookSearchContentRepository,
    private val books: BookRepository,
    private val rules: ReplaceRuleRepository,
    private val replacements: ApplyReplaceRulesUseCase,
    @DefaultDispatcher private val dispatcher: CoroutineDispatcher,
) {
    operator fun invoke(bookId: BookId, query: BookSearchQuery): Flow<BookSearchResult> = flow {
        if (query.text.isBlank()) {
            emit(BookSearchResult(finished = true))
            return@flow
        }
        try {
            require(query.text.length <= BookSearchQuery.MAX_LENGTH) { "搜索词最多 ${BookSearchQuery.MAX_LENGTH} 字" }
            val book = requireNotNull(books.getBook(bookId)) { "图书已不存在" }
            val snapshot = contents.snapshot(bookId)
            require(sourceMatches(book, snapshot)) { "书源已变化，请重新搜索" }
            val key = rulesKey(book.origin)
            BookSearchRun(contents, replacements, snapshot, query, book.origin, key, book.name) {
                rulesKey(book.origin)
            }
                .run { emit(it) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            emit(BookSearchResult(finished = true, error = error.message ?: "搜索失败，请重试"))
        }
    }.flowOn(dispatcher)

    suspend fun validate(bookId: BookId, hit: BookSearchHit): Boolean = withContext(dispatcher) {
        try {
            if (hit.matchStart < 0 || hit.matchEnd <= hit.matchStart || hit.matchEnd > hit.excerpt.length) {
                return@withContext false
            }
            val query = hit.excerpt.substring(hit.matchStart, hit.matchEnd)
            val book = books.getBook(bookId) ?: return@withContext false
            val snapshot = contents.snapshot(bookId)
            if (!sourceMatches(book, snapshot)) return@withContext false
            val key = rulesKey(book.origin)
            key == hit.rulesKey && snapshot.sourceKey == hit.locator.sourceKey && BookSearchRun(
                contents,
                replacements,
                snapshot,
                BookSearchQuery(query, true, hit.locator.chapterIndex),
                book.origin,
                key,
                book.name,
            ) { rulesKey(book.origin) }.validate(hit)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    private fun sourceMatches(book: Book, snapshot: BookSearchSnapshot): Boolean = snapshot.isLocal == book.isLocal && (
        snapshot.isLocal || snapshot.sourceKey ==
            ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.id.value })
        )

    private suspend fun rulesKey(origin: String): String {
        if (origin.startsWith("loc_book")) return "local-original-v1"
        val enabled = rules.getEnabledFor(origin).filter { it.scopeContent || it.scopeTitle }
        val fields = enabled.flatMap { rule ->
            listOf(
                rule.id.toString(),
                rule.pattern,
                rule.replacement,
                rule.isRegex.toString(),
                rule.scopeContent.toString(),
                rule.scopeTitle.toString(),
                rule.sortOrder.toString(),
                rule.scope.orEmpty(),
                rule.excludeScope.orEmpty(),
                rule.timeoutMillisecond.toString(),
            )
        }
        return MessageDigest.getInstance("SHA-256").digest(
            fields.joinToString { "${it.length}:$it" }.toByteArray(),
        ).joinToString("") { "%02x".format(it) }
    }
}
