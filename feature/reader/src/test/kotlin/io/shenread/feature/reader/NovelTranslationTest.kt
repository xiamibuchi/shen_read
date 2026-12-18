package io.shenread.feature.reader

import io.shenread.core.contracts.translation.TextTranslationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class NovelTranslationTest {
    @Test
    fun paragraphAnchorsStayInOriginalTextAcrossDisplayModes() {
        val paragraphs = novelParagraphs("第一段\r\n\n  第二段\u2029第三段")
        assertEquals(listOf(0, 6, 12), paragraphs.map(NovelParagraph::offset))
        val second = paragraphs[paragraphs.indexAt(9)]
        assertEquals("  第二段", second.text)
        assertEquals(listOf(second.text), NovelDisplayMode.ORIGINAL.visibleText(second.text, "Second"))
        assertEquals(listOf(second.text, "Second"), NovelDisplayMode.BILINGUAL.visibleText(second.text, "Second"))
        assertEquals(listOf("Second"), NovelDisplayMode.TRANSLATED.visibleText(second.text, "Second"))
        assertEquals(listOf(second.text), NovelDisplayMode.TRANSLATED.visibleText(second.text, null))
    }

    @Test
    fun missingBatchDoesNotShiftTranslationsAndCompletedParagraphsAreReusedOnRetry() = runTest {
        val requests = mutableListOf<List<String>>()
        var incomplete = true
        val provider = translator { texts ->
            requests += texts
            if (incomplete && "B" in texts) emptyList() else texts.map { "translated $it" }
        }
        val cache = NovelTranslationCache()
        val profile = NovelTranslationProfile("one", "ja", "zh")
        val session = NovelTranslationSession(profile, provider, cache, batchSize = 1)
        val paragraphs = listOf(NovelParagraph(0, "A"), NovelParagraph(3, "B"), NovelParagraph(6, "A"))
        val translated = mutableMapOf<Int, String>()

        val result = runCatching {
            session.translate(paragraphs) { paragraph, value -> translated[paragraph.offset] = value }
        }
        assertTrue(result.isFailure)
        assertEquals(mapOf(0 to "translated A", 6 to "translated A"), translated)
        assertNull(cache.get(profile.copy(target = "en"), "A"))

        incomplete = false
        session.translate(paragraphs) { paragraph, value -> translated[paragraph.offset] = value }
        assertEquals(listOf(listOf("A"), listOf("B"), listOf("B")), requests)
        assertEquals("translated B", translated[3])
    }

    @Test
    fun onlyVisibleParagraphsAndTheirNextNeighborsAreScheduled() {
        assertEquals(listOf(5, 6, 7, 8, 9), novelTranslationOrder(listOf(5, 6), 14))
        assertEquals(listOf(12, 13), novelTranslationOrder(listOf(12, 13), 14))
        assertTrue(novelTranslationOrder(emptyList(), 14).isEmpty())
    }

    private fun translator(block: (List<String>) -> List<String>) = object : TextTranslationProvider {
        override val id = "test"
        override suspend fun translate(sourceLanguage: String, targetLanguage: String, texts: List<String>) =
            block(texts)
    }
}
