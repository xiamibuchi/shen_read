package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.StringReader

class ChunkedEpubTextSearchTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun distantUnidentifiedParagraphKeepsItsOriginalSelector() = runTest {
        val index = prepare((1..2400).joinToString("") { "<p>第 $it 段 " + "正文".repeat(20) + "</p>" })
        val match = search(index, "第 2399 段").single()
        assertEquals("body>p:nth-of-type(2399)", match.location.cssSelector)
        assertEquals("chapter.xhtml", match.location.href)
        assertTrue(match.location.progression!! > .9)
        assertFalse(match.location.toString().contains("shenread-node-"))
    }

    @Test fun inlineTextContinuesAcrossFilesWithoutInventedSpaceOrNewline() = runTest {
        val html = "<div id='root'>" + (1..100).joinToString("") {
            "<em>海第 $it 段 " + "正文".repeat(15) + "山</em>"
        } + "</div>"
        val index = prepare(html, target = 1)
        assertEquals(100, index.parts.size)
        val matches = search(index, "山海")
        assertEquals(99, matches.size)
        assertTrue(matches.all { it.location.cssSelector == "#root" && it.quote == "山海" })
        assertTrue(search(index, "山 海").isEmpty())
    }

    @Test fun crossPartParagraphMatchKeepsFullResultQuoteAndAnAnchorInItsStartingPart() = runTest {
        val html = (1..40).joinToString("") { "<p>普通段落 $it</p>" } +
            "<p id='start'>章节尾巴</p><p id='end'>头部正文</p>"
        val index = prepare(html, target = 1)
        val match = search(index, "尾巴\n头部").single()
        assertEquals("尾巴\n头部", match.quote)
        assertEquals("尾巴", match.location.highlight)
        assertEquals("#start", match.location.cssSelector)
        assertTrue(match.location.progression!! > .8)
        val rendered = index.render(match.location)
        assertEquals(index.renderHrefs[index.parts.lastIndex - 1], rendered.href)
    }

    @Test fun hiddenSubtreesAndWhitespaceAgreeWithOriginalSearchAcrossRepeatedAncestors() = runTest {
        val html = "<div> 前文 <em>甲</em> <em>乙</em>" +
            (1..60).joinToString("") { "<section><p>段落 $it 山海\n 经</p><p hidden>隐藏山海经</p></section>" } +
            "<div aria-hidden='true'><p>隐藏山海经</p></div><p>末尾正文</p></div>"
        val index = prepare(html, target = 350)
        for (query in listOf("甲 乙", "山海 经", "隐藏山海经", "末尾正文", "经\n段落")) {
            val expected = mutableListOf<BoundedEpubMatcher.Match>()
            LargeEpubTextSearch.scan(html.toByteArray(), EpubLocation("chapter.xhtml"), BookSearchQuery(query)) {
                expected += it
                true
            }
            val actual = search(index, query)
            assertEquals(query, expected.map { it.quote }, actual.map { it.quote })
            assertEquals(query, expected.map { it.sequence }, actual.map { it.sequence })
        }
    }

    @Test fun earlyStopDoesNotOpenLaterFilesAndCancellationPropagates() = runTest {
        val index = prepare((1..100).joinToString("") { "<p id='p$it'>正文 $it</p>" }, target = 1)
        File(index.directory, index.parts.last().fileName).delete()
        assertFalse(ChunkedEpubTextSearch.scan(index, EpubLocation(index.href), BookSearchQuery("正文")) { false })
        try {
            ChunkedEpubTextSearch.scan(index, EpubLocation(index.href), BookSearchQuery("正文")) {
                throw CancellationException("停止搜索")
            }
            fail("取消不能被当成搜索完成")
        } catch (_: CancellationException) {
            // Expected; callers retain cancellation semantics.
        }
    }

    @Test fun corruptedPreparedIdentityFailsInsteadOfSilentlyReturningIncompleteResults() = runTest {
        val index = prepare((1..30).joinToString("") { "<p>正文 $it</p>" }, target = 100)
        File(index.directory, index.parts.first().fileName).writeText("<body><p>坏数据</p></body>")
        try {
            search(index, "正文")
            fail("损坏的缓存必须报告搜索中断")
        } catch (_: IllegalArgumentException) {
            // Expected: do not fall back to allocating a whole original-chapter DOM.
        }
    }

    private fun prepare(body: String, target: Int = 1024): EpubChunkIndex = requireNotNull(
        EpubChunkDocument(temporary.newFolder(), "part", {}, target)
            .split(StringReader("<html><head><title>测试</title></head><body>$body</body></html>"), "chapter.xhtml"),
    )

    private suspend fun search(index: EpubChunkIndex, text: String): List<BoundedEpubMatcher.Match> {
        val matches = mutableListOf<BoundedEpubMatcher.Match>()
        ChunkedEpubTextSearch.scan(index, EpubLocation(index.href), BookSearchQuery(text)) {
            matches += it
            true
        }
        return matches
    }
}
