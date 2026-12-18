package io.shenread.feature.replace

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import io.shenread.core.model.settings.ReplaceRule

/**
 * 替换规则的 JSON 序列化。
 *
 * 导出格式沿用旧版阅读器 的字段名（`pattern` / `replacement` / `isRegex` / …），
 * 这样从旧版阅读导出的规则文件可以直接导入，不用中转。
 *
 * 解析刻意宽松：字段缺失就用默认值 —— 规则文件常被人手改，
 * 因为漏一个可选字段就整份导入失败，比跳过它糟糕得多。
 */
object ReplaceRuleJson {

    private val gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    fun encode(rules: List<ReplaceRule>): String = gson.toJson(rules.map { it.toJsonMap() })

    fun parse(text: String): List<ReplaceRule> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()

        val element = runCatching { JsonParser.parseString(trimmed) }.getOrNull() ?: return emptyList()
        val array = when {
            element.isJsonArray -> element.asJsonArray

            element.isJsonObject -> {
                // 兼容 { "replaceRules": [...] } 这种外壳
                val obj = element.asJsonObject
                obj.get("replaceRules")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?: com.google.gson.JsonArray().apply { add(obj) }
            }

            else -> return emptyList()
        }

        return array.mapNotNull { item ->
            runCatching { item.asJsonObject }.getOrNull()?.let { toRule(it) }
        }
    }

    private fun ReplaceRule.toJsonMap(): Map<String, Any?> = mapOf(
        "name" to name,
        "group" to group,
        "pattern" to pattern,
        "replacement" to replacement,
        "isRegex" to isRegex,
        "isEnabled" to enabled,
        "sortOrder" to sortOrder,
        "order" to sortOrder,
        "scope" to scope,
        "excludeScope" to excludeScope,
        "scopeSourceUrl" to scopeSourceUrl,
        "timeoutMillisecond" to timeoutMillisecond,
        "scopeTitle" to scopeTitle,
        "scopeSource" to scopeSource,
        "scopeContent" to scopeContent,
    )

    private fun toRule(obj: com.google.gson.JsonObject): ReplaceRule? {
        val pattern = obj.str("pattern") ?: return null
        return ReplaceRule(
            name = obj.str("name") ?: pattern.take(NAME_FALLBACK_LENGTH),
            pattern = pattern,
            replacement = obj.str("replacement").orEmpty(),
            isRegex = obj.bool("isRegex") ?: true,
            // 旧版字段名是 isEnabled，这里两个都认
            enabled = obj.bool("isEnabled") ?: obj.bool("enabled") ?: true,
            group = obj.str("group"),
            sortOrder = obj.int("order") ?: obj.int("sortOrder") ?: 0,
            scope = obj.str("scope"),
            excludeScope = obj.str("excludeScope"),
            scopeSourceUrl = obj.str("scopeSourceUrl"),
            timeoutMillisecond = obj.get("timeoutMillisecond")?.let {
                runCatching { it.asLong }.getOrNull()
            } ?: 3000,
            scopeTitle = obj.bool("scopeTitle") ?: false,
            scopeSource = obj.bool("scopeSource") ?: false,
            // 旧版没有作用域字段，语义上都是「作用于正文」
            scopeContent = obj.bool("scopeContent") ?: true,
        )
    }

    private const val NAME_FALLBACK_LENGTH = 12

    private fun com.google.gson.JsonObject.str(key: String): String? = get(key)?.takeIf {
        it.isJsonPrimitive
    }?.asString?.takeIf { it.isNotBlank() }

    private fun com.google.gson.JsonObject.bool(key: String): Boolean? = get(key)?.takeIf {
        it.isJsonPrimitive
    }?.let { runCatching { it.asBoolean }.getOrNull() }

    private fun com.google.gson.JsonObject.int(key: String): Int? = get(key)?.takeIf {
        it.isJsonPrimitive
    }?.let { runCatching { it.asInt }.getOrNull() }
}
