package io.shenread.core.data.source

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreStyle

/** Decode only after evaluating a dynamic rule. Never split commas inside URL request options. */
internal object ExploreRuleCodec {
    private const val SCRIPT_PREFIX_LENGTH = 4
    fun script(raw: String): String? = when {
        raw.startsWith("@js:", true) -> raw.substring(SCRIPT_PREFIX_LENGTH)

        raw.startsWith("<js>", true) -> {
            val end = raw.lastIndexOf("</js>", ignoreCase = true)
            require(end >= SCRIPT_PREFIX_LENGTH) { "发现分类脚本缺少 </js>" }
            raw.substring(SCRIPT_PREFIX_LENGTH, end)
        }

        else -> null
    }

    fun decode(raw: String): List<ExploreKind> {
        val text = raw.trim()
        if (text.isEmpty()) return emptyList()
        if (!text.startsWith("[")) return decodeLegacy(text)
        val array = JsonParser.parseString(text).asJsonArray
        return array.mapNotNull { element ->
            if (!element.isJsonObject) return@mapNotNull null
            val obj = element.asJsonObject
            val title = obj.text("title").orEmpty()
            val url = obj.text("url")
            if (title.isBlank() && url.isNullOrBlank()) return@mapNotNull null
            val style = obj.get("style")?.takeIf { it.isJsonObject }?.asJsonObject
            ExploreKind(
                title = title.ifBlank { url.orEmpty() },
                url = url,
                type = obj.text("type")?.lowercase() ?: "url",
                action = obj.text("action"),
                chars = obj.get("chars")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.mapNotNull { it.takeIf { value -> value.isJsonPrimitive }?.asString }.orEmpty(),
                default = obj.text("default"),
                viewName = obj.text("viewName"),
                icon = obj.text("icon")?.trim()?.takeIf { it.isNotEmpty() },
                style = ExploreStyle(
                    flexGrow = style.number("layout_flexGrow", 0f).coerceAtLeast(0f),
                    flexShrink = style.number("layout_flexShrink", 1f).coerceAtLeast(0f),
                    flexBasisPercent = style.number("layout_flexBasisPercent", -1f).coerceIn(-1f, 1f),
                    wrapBefore = style?.get("layout_wrapBefore")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: false,
                    alignSelf = style?.text("layout_alignSelf") ?: "auto",
                    justifySelf = style?.text("layout_justifySelf") ?: "auto",
                ),
            )
        }
    }

    private fun decodeLegacy(text: String): List<ExploreKind> = text.split(Regex("(?:&&|[\\r\\n])+"))
        // Retain the earlier comma-separated form only when a new named entry follows it.
        .flatMap { it.split(Regex(",(?=[^,{}\\r\\n]+::)")) }
        .mapNotNull { entry ->
            val value = entry.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val split = value.indexOf("::")
            if (split < 0) {
                ExploreKind(value, value.takeIf { it.startsWith("/") || it.startsWith("http", true) })
            } else {
                val title = value.substring(0, split).trim()
                val url = value.substring(split + 2).trim().takeIf { it.isNotEmpty() }
                ExploreKind(title.ifBlank { url.orEmpty() }, url)
            }
        }

    private fun JsonObject.text(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject?.number(key: String, fallback: Float): Float =
        this?.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.toFloatOrNull()?.takeIf { it.isFinite() } ?: fallback
}
