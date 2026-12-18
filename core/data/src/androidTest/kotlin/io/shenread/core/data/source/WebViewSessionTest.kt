package io.shenread.core.data.source

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebViewSessionTest {
    @Test
    fun nullScriptResultWaitsForDelayedMediaInsteadOfFinishingEarly() = runBlocking {
        val runner = WebViewRunner(ApplicationProvider.getApplicationContext())
        val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
            runner.evaluate(
                "<html><script>setTimeout(function(){window.media='https://media.test/episode.mp3'},1000)</script></html>",
                "https://example.com/episode",
                "window.media || null",
            )
        }
        assertEquals("https://media.test/episode.mp3", result)
    }

    @Test
    fun concurrentPagesKeepTheirOwnResults() = runBlocking {
        val runner = WebViewRunner(ApplicationProvider.getApplicationContext())
        val results = (1..8).map { index ->
            async(Dispatchers.IO) {
                runner.evaluate(
                    "<html><body>page-$index</body></html>",
                    "https://example.com/$index",
                    "document.body.textContent",
                )
            }
        }.awaitAll()
        assertEquals((1..8).map { "page-$it" }, results)
    }
}
