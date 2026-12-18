package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/** Records response structure and business status, never tokens, cookies or query values. */
internal class SourceProbeTrace(private val host: HostServices, private val source: String, private val file: File) :
    HostServices by host {
    override suspend fun fetch(spec: RequestSpec): HttpResult {
        val response = host.fetch(spec)
        val evidence = linkedMapOf<String, Any?>(
            "source" to source,
            "method" to spec.method.name,
            "request" to address(spec.url),
            "status" to response.statusCode,
            "finalUrl" to address(response.finalUrl),
        )
        val body = response.body.orEmpty()
        val json = runCatching { JsonParser.parseString(body) }.getOrNull()
        if (json != null && (json.isJsonObject || json.isJsonArray)) {
            val arrays = linkedMapOf<String, Int>()
            val fields = mutableListOf<String>()
            structure(json, "$", 0, arrays, fields)
            evidence["arrays"] = arrays
            evidence["fields"] = fields
            if (json.isJsonObject) {
                evidence["business"] = listOf("code", "statusCode", "apiStatus", "success", "status", "msg", "message")
                    .mapNotNull { key ->
                        json.asJsonObject.get(key)?.takeIf { it.isJsonPrimitive }?.let {
                            key to it.asString.take(MESSAGE_LENGTH)
                        }
                    }.toMap()
            }
        } else {
            evidence["bodyKind"] = if (body.trimStart().startsWith("<")) "html" else "text"
            evidence["title"] = Regex("<title[^>]*>(.*?)</title>", RegexOption.IGNORE_CASE)
                .find(body)?.groupValues?.get(1)?.take(MESSAGE_LENGTH)
        }
        synchronized(lock) { file.appendText(Gson().toJson(evidence) + "\n") }
        return response
    }

    private fun structure(
        value: JsonElement,
        path: String,
        depth: Int,
        arrays: MutableMap<String, Int>,
        fields: MutableList<String>,
    ) {
        if (depth > MAX_DEPTH) return
        when {
            value.isJsonArray -> {
                arrays[path] = value.asJsonArray.size()
                value.asJsonArray.firstOrNull()?.let { structure(it, "$path[0]", depth + 1, arrays, fields) }
            }

            value.isJsonObject -> value.asJsonObject.entrySet().take(MAX_FIELDS).forEach { (key, item) ->
                fields += "$path.$key"
                structure(item, "$path.$key", depth + 1, arrays, fields)
            }
        }
    }

    private fun address(url: String): String = if (url.startsWith("data:")) {
        "data: (local response)"
    } else {
        url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}${it.encodedPath}" }
            ?: url.substringBefore('?').substringBefore('#')
    }

    private companion object {
        val lock = Any()
        const val MAX_DEPTH = 4
        const val MAX_FIELDS = 16
        const val MESSAGE_LENGTH = 160
    }
}
