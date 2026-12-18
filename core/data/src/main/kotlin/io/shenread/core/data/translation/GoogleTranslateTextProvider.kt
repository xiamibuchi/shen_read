package io.shenread.core.data.translation

import com.google.gson.JsonParser
import io.shenread.core.contracts.translation.TextTranslationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Uses Google's public web translation endpoint; no image or account credential is sent. */
class GoogleTranslateTextProvider(private val client: OkHttpClient = OkHttpClient()) : TextTranslationProvider {
    override val id: String = "google-translate-web"

    override suspend fun translate(sourceLanguage: String, targetLanguage: String, texts: List<String>): List<String> =
        withContext(Dispatchers.IO) {
            texts.map { text ->
                ensureActive()
                val url = "https://translate.googleapis.com/translate_a/single".toHttpUrl().newBuilder()
                    .addQueryParameter("client", "gtx")
                    .addQueryParameter("sl", sourceLanguage.ifBlank { "auto" })
                    .addQueryParameter("tl", targetLanguage)
                    .addQueryParameter("dt", "t")
                    .addQueryParameter("q", normalizeJapaneseDialogue(sourceLanguage, text))
                    .build()
                client.newCall(Request.Builder().url(url).get().build()).readTranslation { response ->
                    if (!response.isSuccessful) {
                        throw TranslationHttpException(
                            statusCode = response.code,
                            retryAfterMillis = retryAfterMillis(response.header("Retry-After")),
                            message = "Google 翻译请求失败（HTTP ${response.code}）",
                        )
                    }
                    val segments = JsonParser.parseString(response.body.string()).asJsonArray[0].asJsonArray
                    segments.mapNotNull { segment ->
                        if (!segment.isJsonArray) return@mapNotNull null
                        segment.asJsonArray.firstOrNull()?.takeIf { it.isJsonPrimitive }?.asString
                    }.joinToString("").also { require(it.isNotBlank()) { "Google 翻译返回空译文" } }
                }
            }
        }

    private fun normalizeJapaneseDialogue(sourceLanguage: String, text: String): String {
        val language = sourceLanguage.substringBefore('-').lowercase()
        if (language !in JAPANESE_OR_AUTO || !ARCHAIC_FIRST_PERSON.containsMatchIn(text)) return text
        return text.replace(ARCHAIC_SECOND_PERSON, "$1あなた")
            .replace(ARCHAIC_FIRST_PERSON, "私")
            .replace("っとる", "っている")
    }

    private companion object {
        val JAPANESE_OR_AUTO = setOf("ja", "auto", "")
        val ARCHAIC_FIRST_PERSON = Regex("わっち(?=[はがをにのも])")
        val ARCHAIC_SECOND_PERSON = Regex("""(^|[「『、。！？!?,\s])ぬし(?=[はがをにのも])""")
    }
}
