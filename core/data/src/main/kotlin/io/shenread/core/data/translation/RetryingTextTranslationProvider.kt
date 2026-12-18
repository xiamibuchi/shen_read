package io.shenread.core.data.translation

import io.shenread.core.contracts.translation.TextTranslationProvider
import kotlinx.coroutines.delay
import java.io.IOException

/** Shared bounded retry policy for transient translation transport failures. */
class RetryingTextTranslationProvider(
    private val delegate: TextTranslationProvider,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val initialDelayMillis: Long = DEFAULT_INITIAL_DELAY_MILLIS,
    private val maxDelayMillis: Long = DEFAULT_MAX_DELAY_MILLIS,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val retryIndividually: Boolean = false,
) : TextTranslationProvider {
    init {
        require(maxAttempts >= 1) { "翻译重试次数必须大于 0" }
        require(initialDelayMillis >= 0) { "翻译重试初始延迟不能为负数" }
        require(maxDelayMillis >= initialDelayMillis) { "翻译重试最大延迟不能小于初始延迟" }
    }

    override val id: String = delegate.id

    override suspend fun translate(sourceLanguage: String, targetLanguage: String, texts: List<String>): List<String> =
        if (retryIndividually && texts.size > 1) {
            // Plain text has one request per block. A late failure must not resend earlier blocks.
            texts.map { translateWithRetry(sourceLanguage, targetLanguage, listOf(it)).single() }
        } else {
            translateWithRetry(sourceLanguage, targetLanguage, texts)
        }

    private suspend fun translateWithRetry(
        sourceLanguage: String,
        targetLanguage: String,
        texts: List<String>,
    ): List<String> {
        var attempt = 1
        while (true) {
            try {
                return delegate.translate(sourceLanguage, targetLanguage, texts)
            } catch (error: IOException) {
                val wait = retryDelayMillis(error, attempt) ?: throw error
                sleeper(wait)
                attempt++
            }
        }
    }

    private fun retryDelayMillis(error: IOException, attempt: Int): Long? {
        if (attempt >= maxAttempts || !isRetryable(error)) return null
        val hinted = (error as? TranslationHttpException)?.retryAfterMillis
        var exponential = initialDelayMillis
        repeat((attempt - 1).coerceAtLeast(0)) {
            exponential = (exponential * 2L).coerceAtMost(maxDelayMillis)
        }
        return maxOf(exponential, hinted ?: 0L).coerceAtMost(maxDelayMillis)
    }

    private fun isRetryable(error: IOException): Boolean =
        error !is TranslationHttpException || error.statusCode in RETRYABLE_STATUS_CODES

    private companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val DEFAULT_INITIAL_DELAY_MILLIS = 500L
        const val DEFAULT_MAX_DELAY_MILLIS = 5_000L
        val RETRYABLE_STATUS_CODES = setOf(408, 425, 429, 500, 502, 503, 504)
    }
}
