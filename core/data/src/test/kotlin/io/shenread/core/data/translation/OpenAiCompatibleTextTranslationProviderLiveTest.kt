package io.shenread.core.data.translation

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Opt-in live check for a real OpenAI-compatible translation service.
 *
 * This is intentionally disabled unless SHENREAD_TRANSLATION_LIVE_BASE_URL is
 * set, so normal CI never needs credentials or network access. Ollama works
 * here without a paid account; use http://127.0.0.1:11434/v1 on the host or
 * http://10.0.2.2:11434/v1 from an Android emulator.
 */
class OpenAiCompatibleTextTranslationProviderLiveTest {
    @Test
    fun translatesThroughConfiguredLiveProvider() = runBlocking {
        val baseUrl = System.getenv("SHENREAD_TRANSLATION_LIVE_BASE_URL")
            ?.trim()
            ?.takeIf(String::isNotBlank)
        assumeTrue(
            "Set SHENREAD_TRANSLATION_LIVE_BASE_URL to opt into the live translation test",
            baseUrl != null,
        )

        val model = System.getenv("SHENREAD_TRANSLATION_LIVE_MODEL")
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: "qwen2.5:3b"
        // Ollama ignores this value; hosted providers can use their real key.
        val apiKey = System.getenv("SHENREAD_TRANSLATION_LIVE_KEY")
            ?.trim()
            ?.takeIf(String::isNotBlank)
            ?: "ollama-local"
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.MINUTES)
            .build()

        val result = OpenAiCompatibleTextTranslationProvider(
            baseUrl = checkNotNull(baseUrl),
            apiKey = apiKey,
            model = model,
            client = client,
        ).translate(
            sourceLanguage = "ja",
            targetLanguage = "zh-CN",
            texts = listOf("こんにちは", "これはテストです"),
        )

        assertEquals("live provider must return one translation per input", 2, result.size)
        assertTrue("live provider returned an empty translation", result.all(String::isNotBlank))
    }
}
