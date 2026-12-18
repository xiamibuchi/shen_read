package io.shenread.engine.grammar

/**
 * 规则管道切分：`<js>…</js>` / `@js:…` / `@webjs:…` 把一个规则串拆成多段。
 *
 * 真实书源里 `$.name@js:result.trim()`、`h4@a@href@js:'https://x'+result`
 * 这种「取到值再用 JS 变换」的写法很常见（语料 18,161 条规则里占 6.2%）。
 * 必须按段顺序求值，前一段的输出作为后一段的 `result`。
 *
 * 注意 `@js:([\w\W]*)` 是**贪婪到串尾**，所以 `@js:` 只能出现在最后一段 ——
 * 这与旧实现 `AppPattern.JS_PATTERN` 的行为一致。
 */
object RulePipeline {

    /** `<js>…</js>`：可多次出现，可与其他段混排。 */
    private val JS_TAG = Regex("""<js>([\w\W]*?)</js>""", RegexOption.IGNORE_CASE)

    /** `@js:…`：贪婪到串尾。 */
    private val JS_PREFIX = Regex("""@js:([\w\W]*)""", RegexOption.IGNORE_CASE)

    /** `@webjs:…`：贪婪到串尾，至少 5 字符。 */
    private val WEB_JS = Regex("""@webjs:([\w\W]{5,})""", RegexOption.IGNORE_CASE)

    private const val MIN_WEB_JS = 5

    /**
     * 拆成有序片段。单段规则返回长度 1 的列表。
     *
     * 纯 JS 规则（以 `@js:` 或 `<js>` 开头）返回单个 Js 片段，前面的空文本被丢弃。
     */
    fun split(rule: String): List<SourceRule> {
        if (rule.isEmpty()) return emptyList()
        val segments = ArrayList<SourceRule>()
        var cursor = 0

        while (cursor < rule.length) {
            val next = findNext(rule, cursor) ?: break
            if (next.start > cursor) {
                val literal = rule.substring(cursor, next.start)
                if (literal.isNotBlank()) segments += SourceRule(literal)
            }
            segments += next.segment
            cursor = next.end
        }

        if (cursor < rule.length) {
            val tail = rule.substring(cursor)
            if (tail.isNotBlank()) segments += SourceRule(tail)
        }

        // 整段都是 JS 且没有尾巴时，cursor 已到串尾，segments 即结果
        return segments
    }

    private class Match(val start: Int, val end: Int, val segment: SourceRule)

    /** 取 `from` 之后最早出现的 JS 片段。 */
    private fun findNext(rule: String, from: Int): Match? {
        val candidates = buildList {
            JS_TAG.find(rule, from)?.let { m ->
                add(Match(m.range.first, m.range.last + 1, SourceRule(m.groupValues[1], RuleMode.Js)))
            }
            JS_PREFIX.find(rule, from)?.let { m ->
                add(Match(m.range.first, m.range.last + 1, SourceRule(m.groupValues[1], RuleMode.Js)))
            }
            WEB_JS.find(rule, from)?.let { m ->
                val script = m.groupValues[1]
                if (script.length >= MIN_WEB_JS) {
                    add(Match(m.range.first, m.range.last + 1, SourceRule(script, RuleMode.WebJs)))
                }
            }
        }
        return candidates.minByOrNull { it.start }
    }

    /** 是否含可切分的 JS 片段（用于快速排除，避免每条规则都走切分）。 */
    fun hasJsSegment(rule: String): Boolean = rule.contains("<js>", ignoreCase = true) ||
        rule.contains("@js:", ignoreCase = true) ||
        rule.contains("@webjs:", ignoreCase = true)
}
