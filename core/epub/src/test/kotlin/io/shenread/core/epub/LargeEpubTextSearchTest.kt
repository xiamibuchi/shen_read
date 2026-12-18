package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LargeEpubTextSearchTest {
    @Test fun inlineElementsAndChunkBoundariesDoNotInventNewlines() = runTest {
        val html = "<p id='one'>" + "甲".repeat(4095) + "山<em>海</em>经 &amp; 后文</p>"
        val matches = search(html, "山海经 & 后文")
        assertEquals(1, matches.size)
        assertEquals("#one", matches.single().location.cssSelector)
    }

    @Test fun blocksRemainSeparateAndHiddenAndScriptTextIsExcluded() = runTest {
        val html = "<p> 山海 \n</p><p> 经文 </p><script>山海经文</script><p hidden>山海经文</p>"
        assertTrue(search(html, "山海经文").isEmpty())
        assertEquals("body", search(html, "山海\n经文").single().location.cssSelector)
    }

    @Test fun manySiblingParagraphsHaveExactSelectorsAndBoundedMatches() = runTest {
        val html = (1..12_000).joinToString("") { "<p>段落 $it 正文</p>" }
        val match = search(html, "段落 11990 正文").single()
        assertEquals("body>p:nth-of-type(11990)", match.location.cssSelector)
        assertTrue(match.excerpt.length <= 128)
    }

    private suspend fun search(html: String, query: String): List<BoundedEpubMatcher.Match> {
        val matches = mutableListOf<BoundedEpubMatcher.Match>()
        LargeEpubTextSearch.scan(html.toByteArray(), EpubLocation("chapter.xhtml"), BookSearchQuery(query)) {
            matches += it
            true
        }
        return matches
    }
}
