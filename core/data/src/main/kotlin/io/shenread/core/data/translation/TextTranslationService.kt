package io.shenread.core.data.translation

import io.shenread.core.contracts.translation.TextTranslationProvider
import io.shenread.core.model.translation.TranslationProviderKind
import io.shenread.core.model.translation.TranslationResponseFormat
import io.shenread.core.model.translation.TranslationServiceSettings
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TextTranslationService @Inject constructor(private val store: TranslationServiceSettingsStore) {
    suspend fun configuration(): TranslationServiceSettings = store.settings.first()

    fun readingChoice(bookId: String) = store.readingChoice(bookId)

    suspend fun selectReadingChoice(bookId: String, choice: ReadingTranslationChoice) =
        store.selectReadingChoice(bookId, choice)

    suspend fun configurationFor(provider: TranslationProviderKind?): TranslationServiceSettings {
        val configuration = configuration()
        return if (provider == null) configuration else configuration.copy(provider = provider)
    }

    suspend fun useGoogle() = store.selectProvider(TranslationProviderKind.GOOGLE)

    fun provider(settings: TranslationServiceSettings): TextTranslationProvider {
        check(!settings.needsProviderSetup) { "请选择 Google 翻译，或在翻译服务设置中配置 API Key" }
        return RetryingTextTranslationProvider(
            when (settings.provider) {
                TranslationProviderKind.OPENAI_COMPATIBLE ->
                    OpenAiCompatibleTextTranslationProvider(
                        settings.baseUrl,
                        settings.apiKey,
                        settings.model,
                        responseFormat = settings.responseFormat,
                    )

                TranslationProviderKind.GOOGLE -> GoogleTranslateTextProvider()
            },
            retryIndividually = settings.provider == TranslationProviderKind.OPENAI_COMPATIBLE &&
                settings.responseFormat == TranslationResponseFormat.PLAIN_TEXT,
        )
    }

    suspend fun translateSelection(text: String, settings: TranslationServiceSettings): String {
        val source = settings.sourceLanguage.takeUnless { it == settings.targetLanguage } ?: "auto"
        return provider(settings).translate(source, settings.targetLanguage, listOf(text))
            .singleOrNull()?.takeIf(String::isNotBlank) ?: error("翻译服务未返回译文")
    }
}
