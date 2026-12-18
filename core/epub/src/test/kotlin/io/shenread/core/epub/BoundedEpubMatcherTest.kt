package io.shenread.core.epub

import io.shenread.core.model.book.BookSearchQuery
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class BoundedEpubMatcherTest {
    private val paragraph = EpubLocation("chapter.xhtml", cssSelector = "#paragraph")

    @Test fun chineseSubstringHasBoundedContextAndExactExcerptIndices() = runTest {
        val text = "前".repeat(80) + "山海经" + "后".repeat(80)
        val matches = mutableListOf<BoundedEpubMatcher.Match>()
        BoundedEpubMatcher(BookSearchQuery("山海")).accept(text, paragraph) {
            matches.add(it)
            true
        }
        val hit = matches.single()
        assertEquals("山海", hit.excerpt.substring(hit.matchStart, hit.matchStart + 2))
        assertEquals(48, hit.location.before!!.length)
        assertEquals(48, hit.location.after!!.length)
        assertEquals(paragraph.cssSelector, hit.location.cssSelector)
    }

    @Test fun caseSensitivityUsesLiteralMatching() = runTest {
        suspend fun count(matchCase: Boolean): Int {
            var count = 0
            BoundedEpubMatcher(BookSearchQuery("Ab.C", matchCase)).accept("ab.C AB.C Ab.C AbxC", paragraph) {
                count++
                true
            }
            return count
        }
        assertEquals(3, count(false))
        assertEquals(1, count(true))
    }

    @Test fun matchesAcrossInternalWindowsAndKeepsExcerptSmall() = runTest {
        val matches = mutableListOf<BoundedEpubMatcher.Match>()
        BoundedEpubMatcher(BookSearchQuery("山海经")).accept("甲".repeat(4095) + "山海经" + "乙".repeat(50_000), paragraph) {
            matches.add(it)
            true
        }
        assertEquals(1, matches.size)
        assertTrue(matches.single().excerpt.length <= 99)
    }

    @Test fun blockElementsHaveNewlineBoundaryAndCrossElementMatchUsesStartAnchor() = runTest {
        val matches = mutableListOf<BoundedEpubMatcher.Match>()
        val matcher = BoundedEpubMatcher(BookSearchQuery("山海\n经文"))
        matcher.accept("前文山海", paragraph) {
            matches.add(it)
            true
        }
        matcher.accept("经文后文", paragraph.copy(cssSelector = "#next")) {
            matches.add(it)
            true
        }
        assertEquals("body", matches.single().location.cssSelector)
        val noInventedMatch = BoundedEpubMatcher(BookSearchQuery("山海经文"))
        noInventedMatch.accept("山海", paragraph) {
            fail()
            true
        }
        noInventedMatch.accept("经文", paragraph.copy(cssSelector = "#next")) {
            fail()
            true
        }
    }

    @Test fun repeatedIndistinguishableAnchorsAreDeduplicatedWithoutWholeParagraphQuotes() = runTest {
        val matches = mutableListOf<BoundedEpubMatcher.Match>()
        BoundedEpubMatcher(BookSearchQuery("甲")).accept("甲".repeat(20_000), paragraph) {
            matches.add(it)
            true
        }
        assertTrue(matches.size < 110)
        assertEquals(matches.map { it.location }.distinct().size, matches.size)
        assertTrue(matches.all { it.excerpt.length <= 97 })
    }

    @Test fun consumerLimitStopsImmediatelyAndCancellationPropagates() = runTest {
        var count = 0
        val complete = BoundedEpubMatcher(BookSearchQuery("山")).accept("山一山二山三", paragraph) {
            ++count < 2
        }
        assertFalse(complete)
        assertEquals(2, count)
        val worker = launch {
            try {
                BoundedEpubMatcher(BookSearchQuery("山")).accept("山一山二", paragraph) {
                    cancel()
                    true
                }
                fail("取消必须向上传播")
            } catch (_: CancellationException) {
                // A cancelled collector must not become a successful truncated result.
            }
        }
        worker.join()
        assertTrue(worker.isCancelled)
    }
}
