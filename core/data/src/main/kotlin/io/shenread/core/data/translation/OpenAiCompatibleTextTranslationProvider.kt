package io.shenread.core.data.translation

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.contracts.translation.TextTranslationProvider
import io.shenread.core.model.translation.TranslationResponseFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class OpenAiCompatibleTextTranslationProvider(
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val client: OkHttpClient = OkHttpClient(),
    private val responseFormat: TranslationResponseFormat = TranslationResponseFormat.JSON_BATCH,
) : TextTranslationProvider {
    private val endpoint = baseUrl.trimEnd('/') + "/chat/completions"
    private val gson = Gson()
    override val id: String = "openai-compatible-text:$model"

    override suspend fun translate(sourceLanguage: String, targetLanguage: String, texts: List<String>): List<String> =
        withContext(Dispatchers.IO) {
            require(apiKey.isNotBlank()) { "OpenAI 兼容翻译服务未配置 API Key" }
            require(model.isNotBlank()) { "OpenAI 兼容翻译服务未配置模型" }
            require(texts.isNotEmpty()) { "翻译文本不能为空" }
            when (responseFormat) {
                TranslationResponseFormat.JSON_BATCH -> translateBatch(sourceLanguage, targetLanguage, texts)

                TranslationResponseFormat.PLAIN_TEXT -> texts.map { text ->
                    ensureActive()
                    translatePlain(sourceLanguage, targetLanguage, text)
                }
            }
        }

    private suspend fun translateBatch(source: String, target: String, texts: List<String>): List<String> {
        val items = texts.mapIndexed { index, text -> mapOf("id" to "t$index", "text" to text) }
        val prompt = gson.toJson(mapOf("source_language" to source, "target_language" to target, "items" to items))
        val content = complete(listOf(message("system", BATCH_PROMPT), message("user", prompt)))
        val result = JsonParser.parseString(content).asJsonObject.getAsJsonArray("translations")
            .map { it.asJsonObject.get("translation").asString }
        require(result.size == texts.size) { "翻译服务返回数量与请求不一致" }
        require(result.all(String::isNotBlank)) { "翻译服务返回空译文" }
        return result
    }

    private suspend fun translatePlain(source: String, target: String, text: String): String {
        val direction = if (source == "auto" || source.isBlank()) "into $target" else "from $source into $target"
        val prompt = "Translate the text below $direction. Return only the translation. " +
            "Preserve paragraph breaks.\n\n$text"
        return complete(listOf(message("user", prompt))).trim().also {
            require(it.isNotBlank()) { "翻译服务返回空译文" }
        }
    }

    private fun message(role: String, content: String) = mapOf("role" to role, "content" to content)

    private suspend fun complete(messages: List<Map<String, String>>): String {
        val body = gson.toJson(mapOf("model" to model, "temperature" to 0, "messages" to messages)).toRequestBody(JSON)
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("Accept", "application/json")
            .post(body)
            .build()
        return client.newCall(request).readTranslation { response ->
            val responseText = response.body.string()
            if (!response.isSuccessful) {
                throw TranslationHttpException(
                    statusCode = response.code,
                    retryAfterMillis = retryAfterMillis(response.header("Retry-After")),
                    message = "翻译服务请求失败（HTTP ${response.code}）",
                )
            }
            JsonParser.parseString(responseText).asJsonObject
                .getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                ?.getAsJsonObject("message")?.get("content")?.takeIf {
                    it.isJsonPrimitive && it.asJsonPrimitive.isString
                }
                ?.asString ?: error("翻译服务响应缺少 choices.message.content")
        }
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val BATCH_PROMPT = """Return JSON only: {"translations":[{"id":"t0","translation":"..."}]}. """ +
            "Keep order and translate every item."
    }
}
