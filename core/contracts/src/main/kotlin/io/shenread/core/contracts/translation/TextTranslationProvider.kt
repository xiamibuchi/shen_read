package io.shenread.core.contracts.translation

/** Generic text translation capability shared by comic, article and future readers. */
interface TextTranslationProvider {
    val id: String

    suspend fun translate(sourceLanguage: String, targetLanguage: String, texts: List<String>): List<String>
}
