package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSearchContentRepository
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReplaceRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SearchBookUseCaseTest {
    private val id = BookId("search-book")
    private val book = Book(id, "书", "作者", "source", null, null, 0, 2, null, null, 0)
    private val source = ReadingSource.key(book.origin, book.sourceBookUrl)
    private val chapters = (0..1).map { BookChapter(id, it, "第${it + 1}章", url = "chapter/$it") }
    private val books = mockk<BookRepository>()
    private val rules = mockk<ReplaceRuleRepository>()
    private var enabled = emptyList<ReplaceRule>()
    private val contents = SearchContents()
    private val search = SearchBookUseCase(contents, books, rules, ApplyReplaceRulesUseCase(rules), Dispatchers.Default)

    init {
        coEvery { books.getBook(id) } returns book
        coEvery { rules.getEnabledFor(any()) } answers { enabled }
    }

    @Test fun localSearchKeepsOriginalTextAndSurvivesGlobalRuleChanges() = runTest {
        coEvery { books.getBook(id) } returns book.copy(origin = "loc_book")
        contents.local = true
        contents.sourceKey = null
        contents.windows[0] = listOf(content(0, "头广告甲尾").copy(isLocal = true, sourceKey = null))
        enabled = listOf(ReplaceRule(name = "删除", pattern = "广告"))
        val hit = search(id, BookSearchQuery("广告")).last().hits.single()
        assertThat(hit.locator.offset).isEqualTo(1L)
        enabled = listOf(ReplaceRule(name = "改正文", pattern = "广告", replacement = "其他文字"))
        assertThat(search.validate(id, hit)).isTrue()
        assertThat(search(id, BookSearchQuery("其他文字")).last().hits).isEmpty()
        io.mockk.coVerify(exactly = 0) { rules.getEnabledFor(any()) }
    }

    @Test fun literalChineseCaseAndChapterScopeReportPartialCoverage() = runTest {
        contents.put(0, "中文. 中文? aBc ABC")
        val literal = search(id, BookSearchQuery("中文.")).last()
        assertThat(literal.hits).hasSize(1)
        assertThat(literal.cachedChapters).isEqualTo(1)
        assertThat(literal.skippedChapters).isEqualTo(1)
        assertThat(literal.totalChapters).isEqualTo(2)
        assertThat(search(id, BookSearchQuery("abc")).last().hits).hasSize(2)
        assertThat(search(id, BookSearchQuery("ABC", matchCase = true)).last().hits).hasSize(1)
        assertThat(search(id, BookSearchQuery("中文", chapterIndex = 1)).last().hits).isEmpty()
        assertThat(contents.readChapters).doesNotContain(1)
    }

    @Test fun visibleReplacementsKeepOriginalRangeAndInvalidateWhenRulesChange() = runTest {
        contents.put(0, "头广告甲尾")
        enabled = listOf(
            ReplaceRule(name = "删除", pattern = "广告"),
            ReplaceRule(id = 1, name = "展开", pattern = "甲", replacement = "测试词"),
        )
        val hit = search(id, BookSearchQuery("测试词")).last().hits.single()
        assertThat(hit.locator.offset).isEqualTo(3L)
        assertThat(hit.locator.endOffset).isEqualTo(4L)
        assertThat(hit.locator.quote).startsWith("甲")
        assertThat(search.validate(id, hit)).isTrue()
        enabled = enabled.map { it.copy(replacement = "别的") }
        assertThat(search.validate(id, hit)).isFalse()
    }

    @Test fun revisionOrSourceChangesInvalidatePreviouslyFoundText() = runTest {
        contents.put(0, "相同正文的目标")
        val hit = search(id, BookSearchQuery("目标")).last().hits.single()
        contents.put(0, "相同正文的目标", revision = "new-revision")
        assertThat(search.validate(id, hit)).isFalse()
        contents.sourceKey = "new-source"
        assertThat(search.validate(id, hit)).isFalse()
    }

    @Test fun expansionHitsKeepDistinctDisplayCoordinatesForTheSameOriginalRange() = runTest {
        contents.put(0, "abc")
        enabled = listOf(ReplaceRule(name = "展开", pattern = "abc", replacement = "xyzxyz"))
        val hits = search(id, BookSearchQuery("xyz")).last().hits
        assertThat(hits).hasSize(2)
        assertThat(hits.map { it.id }.distinct()).hasSize(2)
        assertThat(hits.map { it.locator.offset to it.locator.endOffset }.distinct()).hasSize(1)
        assertThat(hits.map { it.displayStartInChapter }).containsExactly(0L, 3L).inOrder()
        assertThat(hits.map { it.displayEndInChapter }).containsExactly(3L, 6L).inOrder()
        assertThat(search.validate(id, hits[0])).isTrue()
        assertThat(search.validate(id, hits[1])).isTrue()
        assertThat(search.validate(id, hits[1].copy(displayStartInChapter = 1))).isFalse()
    }

    @Test fun zeroWidthInsertionsRetainEmptyOriginalRangesAndVerifiableDisplayMatches() = runTest {
        contents.put(0, "aa")
        enabled = listOf(ReplaceRule(name = "插入", pattern = "(?=a)", replacement = "xyz", isRegex = true))
        val hits = search(id, BookSearchQuery("xyz")).last().hits
        assertThat(hits.map { it.id }.distinct()).hasSize(2)
        assertThat(hits.map { it.locator.offset }).containsExactly(0L, 1L).inOrder()
        assertThat(hits.all { it.locator.offset == it.locator.endOffset }).isTrue()
        assertThat(hits.map { it.displayStartInChapter }).containsExactly(0L, 4L).inOrder()
        hits.forEach { assertThat(search.validate(id, it)).isTrue() }
    }

    @Test fun crossWindowMatchesAreUniqueAndValidationSeeksNearTheHit() = runTest {
        val text = "x".repeat(402) + "跨块目标" + "y".repeat(600)
        contents.windows[0] = text.chunked(101).mapIndexed { index, value ->
            content(0, value).copy(windowOffset = index * 101L, chapterLength = text.length.toLong())
        }
        val hit = search(id, BookSearchQuery("跨块目标")).last().hits.single()
        assertThat(hit.locator.offset).isEqualTo(402L)
        contents.readOffsets.clear()
        contents.emitted = 0
        assertThat(search.validate(id, hit)).isTrue()
        assertThat(contents.readOffsets.single()).isEqualTo(147L)
        assertThat(contents.emitted).isLessThan(contents.windows.getValue(0).size)
    }

    @Test fun overlappingHitsAreNotRepeatedFromTheTail() = runTest {
        contents.windows[0] = listOf("aa", "aa", "aa").mapIndexed { index, value ->
            content(0, value).copy(windowOffset = index * 2L, chapterLength = 6)
        }
        val hits = search(id, BookSearchQuery("aaa")).last().hits
        assertThat(hits.map { it.locator.offset }).containsExactly(0L, 1L, 2L, 3L).inOrder()
    }

    @Test fun longChaptersWithWholeChapterRulesRefuseAnUnfaithfulSearch() = runTest {
        contents.windows[0] = listOf(content(0, "原文").copy(chapterLength = 1000))
        enabled = listOf(ReplaceRule(name = "替换", pattern = "原文", replacement = "可见"))
        val result = search(id, BookSearchQuery("原文")).last()
        assertThat(result.error).contains("整章替换规则")
        assertThat(result.hits).isEmpty()
        contents.windows[0] = listOf(contents.windows.getValue(0).single().copy(applyReplacements = false))
        assertThat(search(id, BookSearchQuery("原文")).last().hits).hasSize(1)
    }

    @Test fun hitLimitAndBatchesKeepMemoryBounded() = runTest {
        contents.put(0, "中".repeat(700))
        val results = search(id, BookSearchQuery("中")).toList()
        assertThat(results.last().hits).hasSize(BookSearchQuery.MAX_HITS)
        assertThat(results.last().limited).isTrue()
        assertThat(results.any { !it.finished && it.hits.size == 25 }).isTrue()
        assertThat(results.any { !it.finished && it.hits.size == 1 && it.scannedChapters == 0 }).isTrue()
        assertThat(search(id, BookSearchQuery("x".repeat(129))).last().error).contains("128")
    }

    @Test fun continuationFindsEveryMatchAcrossWindowsWithoutRescanningEarlierChapters() = runTest {
        contents.put(0, "目标".repeat(10))
        val text = "甲目标乙".repeat(1100)
        contents.windows[1] = text.chunked(137).mapIndexed { index, value ->
            content(1, value).copy(windowOffset = index * 137L, chapterLength = text.length.toLong())
        }
        val all = mutableListOf<BookSearchHit>()
        var query = BookSearchQuery("目标")
        do {
            val result = search(id, query).last()
            assertThat(result.error).isNull()
            assertThat(result.hits.size).isAtMost(500)
            all += result.hits
            val cursor = result.nextCursor ?: break
            query = query.copy(continuation = cursor)
        } while (true)
        assertThat(all).hasSize(1110)
        assertThat(all.map { it.id }.distinct()).hasSize(1110)
        assertThat(contents.readChapters.count { it == 0 }).isEqualTo(1)
        assertThat(contents.readOffsets.drop(2).all { it > 0 }).isTrue()
        assertThat(search.validate(id, all[700])).isTrue()
    }

    @Test fun continuationPreservesOverlappingAndExpandedMatchesAndExactBoundaryHasNoNextPage() = runTest {
        contents.put(0, "a".repeat(504))
        val first = search(id, BookSearchQuery("aaa")).last()
        val second = search(id, BookSearchQuery("aaa", continuation = first.nextCursor)).last()
        assertThat(second.hits.map { it.locator.offset }).containsExactly(500L, 501L).inOrder()
        assertThat(second.nextCursor).isNull()
        contents.put(0, "a")
        enabled = listOf(ReplaceRule(name = "展开", pattern = "a", replacement = "目标".repeat(530)))
        val expanded = search(id, BookSearchQuery("目标")).last()
        val tail = search(id, BookSearchQuery("目标", continuation = expanded.nextCursor)).last()
        assertThat(tail.error).isNull()
        assertThat(tail.hits).hasSize(30)
        assertThat(tail.hits.first().displayStartInChapter).isEqualTo(1000)
        enabled = emptyList()
        contents.put(0, "中".repeat(500))
        val exact = search(id, BookSearchQuery("中")).last()
        assertThat(exact.hits).hasSize(500)
        assertThat(exact.limited).isFalse()
        assertThat(exact.nextCursor).isNull()
    }

    @Test fun changedRulesOrQueryRejectContinuationBeforeReadingAnotherChapter() = runTest {
        contents.put(0, "中".repeat(501))
        val cursor = search(id, BookSearchQuery("中")).last().nextCursor!!
        contents.readChapters.clear()
        val changed = search(id, BookSearchQuery("其他", continuation = cursor)).last()
        assertThat(changed.error).contains("搜索条件已变化")
        assertThat(contents.readChapters).isEmpty()
        enabled = listOf(ReplaceRule(name = "改正文", pattern = "中", replacement = "字"))
        assertThat(search(id, BookSearchQuery("中", continuation = cursor)).last().error).contains("已变化")
        assertThat(contents.readChapters).isEmpty()
    }

    @Test fun changedCacheReportsPartialSearchAndCancellationEscapes() = runTest {
        contents.put(0, "目标")
        contents.current = false
        val stale = search(id, BookSearchQuery("目标")).last()
        assertThat(stale.hits).hasSize(1)
        assertThat(stale.error).contains("正文或替换规则已变化")
        contents.cancelRead = true
        var cancelled = false
        try {
            search(id, BookSearchQuery("目标")).toList()
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertThat(cancelled).isTrue()
    }

    private fun content(index: Int, text: String, revision: String = "revision") = ChapterContent(
        chapters[index],
        text,
        revision = revision,
        sourceKey = source,
    )

    private inner class SearchContents : BookSearchContentRepository {
        var local = false
        val windows = mutableMapOf<Int, List<ChapterContent>>()
        val readChapters = mutableListOf<Int>()
        val readOffsets = mutableListOf<Long>()
        var sourceKey: String? = source
        var current = true
        var cancelRead = false
        var emitted = 0
        fun put(index: Int, text: String, revision: String = "revision") {
            windows[index] = listOf(content(index, text, revision))
        }
        override suspend fun snapshot(bookId: BookId) = BookSearchSnapshot(
            id,
            "snapshot",
            sourceKey,
            chapters,
            windows.keys.toSet(),
            local,
        )
        override fun read(snapshot: BookSearchSnapshot, chapterIndex: Int, offset: Long): Flow<ChapterContent> = flow {
            if (cancelRead) throw CancellationException("cancelled")
            readChapters += chapterIndex
            readOffsets += offset
            windows.getValue(chapterIndex).dropWhile { it.windowOffset + it.originalText.length <= offset }.forEach {
                emitted++
                emit(it)
            }
        }
        override suspend fun isCurrent(snapshot: BookSearchSnapshot) = current
    }
}
