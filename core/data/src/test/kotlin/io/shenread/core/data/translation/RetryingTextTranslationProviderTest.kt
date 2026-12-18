package io.shenread.core.data.translation

import io.shenread.core.contracts.translation.TextTranslationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class RetryingTextTranslationProviderTest {
    @Test
    fun retriesTransportFailuresAndReturnsTheSuccessfulResult() = runTest {
        var calls = 0
        val waits = mutableListOf<Long>()
        val delegate = fakeProvider {
            calls++
            if (calls < 3) throw IOException("connection reset")
            listOf("成功")
        }

        val result = RetryingTextTranslationProvider(
            delegate = delegate,
            initialDelayMillis = 10,
            maxDelayMillis = 100,
            sleeper = { waits += it },
        ).translate("ja", "zh-CN", listOf("テスト"))

        assertEquals(listOf("成功"), result)
        assertEquals(3, calls)
        assertEquals(listOf(10L, 20L), waits)
    }

    @Test
    fun doesNotRetryAuthenticationFailures() = runTest {
        var calls = 0
        val error = runCatching {
            RetryingTextTranslationProvider(
                delegate = fakeProvider {
                    calls++
                    throw TranslationHttpException(401, message = "unauthorized")
                },
                sleeper = {},
            ).translate("ja", "zh-CN", listOf("テスト"))
        }.exceptionOrNull()

        assertTrue(error is TranslationHttpException)
        assertEquals(1, calls)
    }

    @Test
    fun individualRetriesDoNotResendAlreadyTranslatedBlocks() = runTest {
        val calls = mutableListOf<String>()
        val delegate = object : TextTranslationProvider {
            override val id: String = "test"

            override suspend fun translate(
                sourceLanguage: String,
                targetLanguage: String,
                texts: List<String>,
            ): List<String> {
                val text = texts.single()
                calls += text
                if (text == "後半" && calls.size == 2) throw IOException("connection reset")
                return listOf(if (text == "前半") "前一段" else "后一段")
            }
        }

        val result = RetryingTextTranslationProvider(delegate, sleeper = {}, retryIndividually = true)
            .translate("ja", "zh-CN", listOf("前半", "後半"))

        assertEquals(listOf("前一段", "后一段"), result)
        assertEquals(listOf("前半", "後半", "後半"), calls)
    }

    private fun fakeProvider(block: suspend () -> List<String>) = object : TextTranslationProvider {
        override val id: String = "test"
        override suspend fun translate(sourceLanguage: String, targetLanguage: String, texts: List<String>) = block()
    }
}
