package io.shenread.core.model.translation

enum class TranslationProviderKind { OPENAI_COMPATIBLE, GOOGLE }

enum class TranslationResponseFormat { JSON_BATCH, PLAIN_TEXT }

data class TranslationServiceSettings(
    val provider: TranslationProviderKind = TranslationProviderKind.OPENAI_COMPATIBLE,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
    val sourceLanguage: String = "auto",
    val targetLanguage: String = "zh-CN",
    val responseFormat: TranslationResponseFormat = TranslationResponseFormat.JSON_BATCH,
) {
    val needsProviderSetup: Boolean
        get() = provider == TranslationProviderKind.OPENAI_COMPATIBLE && apiKey.isBlank()
}
