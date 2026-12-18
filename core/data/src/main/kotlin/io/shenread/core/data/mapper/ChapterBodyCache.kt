package io.shenread.core.data.mapper

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.model.book.ChapterBody

/** A versioned envelope keeps old plain text readable and media URLs byte-for-byte intact. */
internal object ChapterBodyCache {
    private const val PREFIX = "shenread:body:v1:"
    private val gson = Gson()

    fun encode(body: ChapterBody): String {
        if (body is ChapterBody.Text && !body.text.startsWith(PREFIX)) return body.text
        // Explicit keys form the on-disk schema; Kotlin field names may change under R8.
        val value = when (body) {
            is ChapterBody.Text -> mapOf("kind" to "text", "text" to body.text)

            is ChapterBody.Images -> mapOf("kind" to "images", "urls" to body.urls)

            is ChapterBody.Media -> mapOf(
                "kind" to "media",
                "url" to body.url,
                "video" to body.video,
                "lyric" to body.lyric,
                "danmaku" to body.danmaku,
                "headers" to body.headers,
            )

            is ChapterBody.File -> mapOf("kind" to "file", "url" to body.url)

            is ChapterBody.Pdf -> error("本地 PDF 使用托管原件与页码，不写入远程正文缓存")
        }
        return PREFIX + gson.toJson(value)
    }

    fun decode(value: String): ChapterBody? {
        if (!value.startsWith(PREFIX)) return ChapterBody.Text(value)
        return runCatching {
            val json = JsonParser.parseString(value.removePrefix(PREFIX)).asJsonObject
            when (json["kind"].asString) {
                "text" -> ChapterBody.Text(json["text"].asString)

                "images" -> ChapterBody.Images(json["urls"].asJsonArray.map { it.asString })

                "media" -> ChapterBody.Media(
                    json["url"].asString,
                    json["video"].asBoolean,
                    json["lyric"]?.takeUnless { it.isJsonNull }?.asString,
                    json["danmaku"]?.takeUnless { it.isJsonNull }?.asString,
                    json["headers"]?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()
                        ?.associate { it.key to it.value.asString }.orEmpty(),
                )

                "file" -> ChapterBody.File(json["url"].asString)

                else -> null
            }
        }.getOrNull()
    }
}
