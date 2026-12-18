package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.RequestSpec
import java.util.concurrent.ConcurrentHashMap

/** Shared bootstrap for parsing, discovery, images, callbacks and content subscriptions. */
internal object SourceScriptSupport {
    private const val MAX_LIBRARIES = 64
    private const val LIBRARY_CACHE_MS = 3_600_000L
    private const val SCRIPT_PREFIX_LENGTH = 4
    private data class Library(val text: String, val expires: Long)
    private val libraries = ConcurrentHashMap<String, Library>()

    fun invalidateLibrary(sourceKey: String) {
        libraries.keys.removeIf { it.startsWith(sourceKey + "\u0000") }
    }

    suspend fun library(source: BookSource, host: HostServices, runtime: JsRuntime, strict: Boolean = true) {
        val raw = source.jsLib?.trim()?.takeIf(String::isNotEmpty) ?: return
        if (raw.startsWith("{")) {
            JsonParser.parseString(raw).asJsonObject.entrySet().forEach { (_, item) ->
                val url = item.asString
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    val key = source.url + "\u0000" + url
                    val cached = libraries[key]?.takeIf { it.expires > System.currentTimeMillis() }
                    val text = cached?.text ?: host.fetch(RequestSpec(url, cookieTag = source.url)).let {
                        check(it.isSuccessful && !it.body.isNullOrBlank()) { "JS 库下载失败：$url" }
                        it.body!!
                    }.also {
                        if (libraries.size >= MAX_LIBRARIES) libraries.clear()
                        libraries[key] = Library(it, System.currentTimeMillis() + LIBRARY_CACHE_MS)
                    }
                    runtime.evalJsOrThrow(text, null)
                }
            }
        } else {
            if (strict) runtime.evalJsOrThrow(script(raw), null) else runtime.evalJs(script(raw), null)
        }
    }

    fun script(raw: String): String = when {
        raw.startsWith("@js:", true) -> raw.substring(SCRIPT_PREFIX_LENGTH)

        raw.startsWith("<js>", true) -> raw.substring(
            SCRIPT_PREFIX_LENGTH,
            raw.lastIndexOf("</js>", ignoreCase = true),
        )

        else -> raw
    }

    fun headers(raw: String?, evaluate: (String) -> Any?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val value = if (raw.startsWith("@js:", true) || raw.startsWith("<js>", true)) evaluate(script(raw)) else raw
        val json = if (value is String) value else Gson().toJson(value)
        return JsonParser.parseString(json).asJsonObject.entrySet().associate { it.key to it.value.asString }
    }

    fun source(value: BookSource, sessions: SourceSessionRepository?, host: HostServices? = null): ExploreSource {
        val data = ConcurrentHashMap(sessions?.variables(value.url).orEmpty())
        fun read(key: String): String? = sessions?.variables(value.url)?.get(key) ?: data[key]
        fun save(key: String, text: String) {
            data[key] = text
            sessions?.putVariable(value.url, key, text)
        }
        return ExploreSource(
            value,
            { read("source") ?: value.variable },
            { save("source", it) },
            { read("data:$it").orEmpty() },
            { key, text -> save("data:$key", text) },
            cookieWriter = host?.let { transport ->
                { cookie ->
                    transport.removeCookie(value.url, value.url)
                    cookie?.let { transport.setCookie(value.url, value.url, it) }
                }
            },
        )
    }
}
