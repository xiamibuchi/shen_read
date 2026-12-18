package io.shenread.engine.evaluate

import com.jayway.jsonpath.Configuration
import com.jayway.jsonpath.JsonPath
import com.jayway.jsonpath.ReadContext
import io.shenread.engine.grammar.RuleSplitter

/**
 * JSONPath 规则求值（Jayway JsonPath）。
 *
 * 兼容性要点：
 * - 列表结果以 `\n` 连接（旧实现同样处理），书源作者常靠这个拿多值
 * - 规则里的 `&&` / `||` 由**本引擎**先行切分，不会传给 JsonPath ——
 *   旧代码为此专门留了注释，说明这是历史冲突点
 */
object JsonPathRule {

    private val cache = object : LinkedHashMap<String, ReadContext>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ReadContext>?) = size > 16
    }

    @Synchronized
    fun contextOf(json: String): ReadContext = cache.getOrPut(json) { JsonPath.parse(json) }

    fun evaluate(json: String, rule: String): List<String> {
        val segments = RuleSplitter.split(rule)
        return PipeCombinator.combine(segments.segments, segments.operator) { segment ->
            readOnce(contextOf(json), segment.trim())
        }
    }

    fun elements(json: String, rule: String): List<Any> {
        val segments = RuleSplitter.split(rule)
        return PipeCombinator.combine(segments.segments, segments.operator) { segment ->
            readElements(contextOf(json), segment.trim()).map {
                if (it is Map<*, *>) LinkedHashMap(it) else it
            }
        }
    }

    private fun readOnce(context: ReadContext, path: String): List<String> =
        readElements(context, path).map(::asRuleContent).filter(String::isNotEmpty)

    private fun readElements(context: ReadContext, path: String): List<Any> {
        if (path.isEmpty()) return emptyList()
        val normalized = when {
            path.startsWith("$.[") -> "$[" + path.substring(3)
            path.startsWith("$") -> path
            path.startsWith(".") || path.startsWith("[") -> "$" + path
            else -> "$." + path
        }
        return try {
            when (val value = context.read<Any?>(normalized)) {
                null -> emptyList()
                is List<*> -> value.filterNotNull()
                else -> listOf(value)
            }
        } catch (_: Exception) {
            // 路径不存在是常态（书源字段可选），静默返回空
            emptyList()
        }
    }

    /** Object nodes must remain JSON so init/list child rules can parse them again. */
    fun asRuleContent(value: Any): String = if (value is Map<*, *> || value is List<*>) {
        Configuration.defaultConfiguration().jsonProvider().toJson(value)
    } else {
        value.toString()
    }
}
