package io.shenread.core.domain.usecase

import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.model.book.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Resolve against the current source. Ambiguous chapters require an explicit user choice. */
class ResolveReadingPositionUseCase @javax.inject.Inject constructor(
    private val positions: LocalBookRepository,
    private val chapters: LoadChapterUseCase,
    private val books: BookRepository,
) {
    suspend operator fun invoke(
        bookId: BookId,
        anchor: ReadingLocator,
        titleHint: String? = null,
    ): ReadingAnchorMatch {
        val book = books.getBook(bookId) ?: return ReadingAnchorMatch(AnchorMatchKind.MISSING)
        if (book.isLocal && anchor.resource == "txt") {
            val resolved = positions.resolve(bookId, anchor)
            return ReadingAnchorMatch(
                if (resolved ==
                    null
                ) {
                    AnchorMatchKind.MISSING
                } else {
                    AnchorMatchKind.EXACT
                },
                resolved,
            )
        }
        val list = chapters.observeChapters(bookId).first().filterNot { it.isVolume }
        val source = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.id.value })
        val sameSource = anchor.sourceKey == source
        val urlMatches = if (sameSource && !anchor.chapterUrl.isNullOrEmpty()) {
            list.filter { it.url == anchor.chapterUrl }
        } else {
            emptyList()
        }
        val candidates = urlMatches.ifEmpty {
            withContext(Dispatchers.Default) { ChapterTitleMatch.candidates(list, anchor.chapterTitle ?: titleHint) }
        }
        return resolveCandidates(bookId, anchor, candidates, list, source)
    }

    private suspend fun resolveCandidates(
        bookId: BookId,
        anchor: ReadingLocator,
        candidates: List<BookChapter>,
        all: List<BookChapter>,
        source: String,
    ): ReadingAnchorMatch {
        if (candidates.size !=
            1
        ) {
            return ReadingAnchorMatch(AnchorMatchKind.CHOOSE, candidates = candidates.ifEmpty { all })
        }
        val chapter = candidates.single()
        val content = chapters(bookId, chapter.index).getOrNull()
            ?: return ReadingAnchorMatch(AnchorMatchKind.MISSING, candidates = candidates)
        val current = books.getBook(bookId)
        if (current == null ||
            ReadingSource.key(current.origin, current.sourceBookUrl.ifBlank { current.id.value }) != source ||
            (content.sourceKey != null && content.sourceKey != source) || content.chapter.url != chapter.url
        ) {
            return ReadingAnchorMatch(AnchorMatchKind.MISSING)
        }
        if (content.body !is ChapterBody.Text) {
            return nonText(anchor, chapter, source)
        }
        val result = withContext(Dispatchers.Default) { TextAnchorMatch.resolve(anchor, content) }
        return result.copy(candidates = candidates)
    }

    private fun nonText(anchor: ReadingLocator, chapter: BookChapter, source: String): ReadingAnchorMatch =
        if (anchor.sourceKey ==
            source &&
            !anchor.chapterUrl.isNullOrBlank() &&
            anchor.chapterUrl == chapter.url &&
            anchor.resource in setOf("images", "media")
        ) {
            ReadingAnchorMatch(AnchorMatchKind.EXACT, anchor.copy(chapterIndex = chapter.index))
        } else {
            ReadingAnchorMatch(AnchorMatchKind.CHOOSE, candidates = listOf(chapter))
        }
}
