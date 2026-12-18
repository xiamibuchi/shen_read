package io.shenread.engine.grammar

/**
 * 一条已解析的书源规则。
 *
 * 解析分四步，顺序与旧实现一致（顺序会影响结果，不能调换）：
 *
 * 1. **识别模式前缀** —— `@css:` `@xpath:` `@json:` `@@` `/…` `$.…`
 * 2. **抽出 `@put:{…}`** —— 从规则里剥离并存入 [putMap]，在求值前写入变量表
 * 3. **切出内嵌片段** —— `@get:{…}`、`{{…}}`、`$N`
 *    这些片段的值依赖运行时结果，因此不在构造期求值，只在 [render] 期拼装
 * 4. **剥离 `##` 替换段** —— `rule##regex##replacement##`（第四段存在即只替换首个）
 *
 * 注意：`@put` 必须最先剥离。旧实现里少了这一步会导致规则文本里残留
 * `@put:{…}` 被当成选择器，输出静默变空 —— 这是书源作者最容易踩的坑。
 */
class SourceRule(ruleStr: String, forcedMode: RuleMode? = null) {
    val explicitCss: Boolean = ruleStr.trimStart().let {
        it.startsWith("@css:", true) || it.startsWith("@@")
    }

    val mode: RuleMode
    private val rawRule: String
    val putMap: MutableMap<String, String> = HashMap()

    /** 剥离 `##` 后的替换规则；为 null 表示不做替换。 */
    var replaceRegex: String? = null
        private set
    var replacement: String = ""
        private set

    /** `##` 有第四段时为 true —— 只替换第一个匹配。 */
    var replaceFirst: Boolean = false
        private set

    private val parts: List<Part>

    init {
        val detected = detectMode(ruleStr)
        mode = forcedMode ?: detected.mode
        // 显式指定 mode 时，正文仍是整串（JS 片段传入的就是纯脚本）
        rawRule = if (forcedMode != null) ruleStr else detected.body
        parts = parseParts(rawRule)
    }

    /** 片段数量；无内嵌片段时为 1。 */
    val partCount: Int get() = parts.size

    val valueTemplate: Boolean get() = mode == RuleMode.Default && !explicitCss && (
        parts.any { it is Part.OneShotExpression || it is Part.RuledExpression || it is Part.Variable } ||
            rawRule.trimStart().let {
                it.startsWith("http://") || it.startsWith("https://") || it.startsWith("data:") ||
                    (it.startsWith("/") && it.contains('?'))
            }
        )

    /** 求值期使用的规则文本（未渲染时即原文）。 */
    val rule: String get() = rawRule

    /**
     * 用运行时结果把规则文本拼装出来。
     *
     * @param regexGroups 上一步正则匹配出的分组（`$1`、`$2`……）
     * @param variableLookup `@get:{key}` 的取值函数
     * @param expressionEval `{{js}}` 的求值函数
     */
    fun render(
        regexGroups: List<String?>?,
        variableLookup: (String) -> String,
        expressionEval: (String) -> Any?,
    ): Rendered {
        val single = parts.singleOrNull()
        if (single is Part.Literal) {
            return Rendered(single.text, replaceRegex, replacement, replaceFirst)
        }

        val sb = StringBuilder()
        for (part in parts) {
            when (part) {
                is Part.Literal -> sb.append(part.text)

                is Part.RegexGroup ->
                    // 分组取不到时回退成原样的 "$N" 文本（与旧行为一致）
                    sb.append(regexGroups?.getOrNull(part.index) ?: part.literal)

                is Part.OneShotExpression -> sb.append(expressionEval(part.expr).toPlainString())

                is Part.RuledExpression -> sb.append(expressionEval(part.expr).toPlainString())

                is Part.Variable -> sb.append(variableLookup(part.key))
            }
        }
        return Rendered(sb.toString().trim(), replaceRegex, replacement, replaceFirst)
    }

    data class Rendered(
        val rule: String,
        val replaceRegex: String?,
        val replacement: String,
        val replaceFirst: Boolean,
    )

    // ────────────────────────────────────────────────────────────

    private sealed interface Part {
        data class Literal(val text: String) : Part
        data class RegexGroup(val index: Int, val literal: String) : Part
        data class Variable(val key: String) : Part

        /** `{{…}}` —— 内容是 JS 表达式。 */
        data class OneShotExpression(val expr: String) : Part

        /** `{{…}}` 内容是另一条书源规则时，先按规则求值。 */
        data class RuledExpression(val expr: String) : Part
    }

    private data class ModeAndBody(val mode: RuleMode, val body: String)

    private fun detectMode(ruleStr: String): ModeAndBody {
        // 只在「判断前缀」时用 trim 后的副本；返回的正文保留原始首尾空白 ——
        // `##` 替换段里的空格有意义（把多个空白折成一个），整体 trim 会让
        // replacement 变成空串，结果与旧实现不一致。
        val head = ruleStr.trimStart()
        val trimmed = head.trim()
        return when {
            trimmed.startsWith(AT_WEB_JS, ignoreCase = true) ->
                ModeAndBody(RuleMode.WebJs, head.substring(AT_WEB_JS.length).trimStart())

            trimmed.startsWith(AT_JS, ignoreCase = true) ->
                ModeAndBody(RuleMode.Js, head.substring(AT_JS.length).trimStart())

            trimmed.startsWith(AT_CSS, ignoreCase = true) ->
                ModeAndBody(RuleMode.Default, head.substring(AT_CSS.length).trimStart())

            trimmed.startsWith(AT_DOUBLE) -> ModeAndBody(RuleMode.Default, head.substring(AT_DOUBLE.length))

            trimmed.startsWith(AT_XPATH, ignoreCase = true) ->
                ModeAndBody(RuleMode.XPath, head.substring(AT_XPATH.length))

            trimmed.startsWith(AT_JSON, ignoreCase = true) ->
                ModeAndBody(RuleMode.Json, head.substring(AT_JSON.length))

            looksLikeJsonPath(trimmed) -> ModeAndBody(RuleMode.Json, head)

            // XPath 特征明显：以 / 开头
            trimmed.startsWith("/") && !trimmed.startsWith("//") && trimmed.contains('?') ->
                ModeAndBody(RuleMode.Default, head)

            trimmed.startsWith("/") -> ModeAndBody(RuleMode.XPath, head)

            else -> ModeAndBody(RuleMode.Default, head)
        }
    }

    private fun looksLikeJsonPath(rule: String): Boolean = rule.startsWith("$.") || rule.startsWith("$[")

    private fun parseParts(ruleStr: String): List<Part> {
        // 1. 剥离 @put:{...}
        val withoutPut = stripPut(ruleStr)

        // 2. 剥离 ## 替换段（必须在 {{}} 切分之前：替换段里可能含 {{ }}）
        val segments = withoutPut.split(REPLACE_SEPARATOR)
        replaceRegex = segments.getOrNull(IDX_REPLACE_REGEX)
        replacement = segments.getOrNull(IDX_REPLACEMENT).orEmpty()
        replaceFirst = segments.size > IDX_REPLACE_FIRST

        // 3. 切内嵌片段
        return scanParts(segments[IDX_RULE])
    }

    private fun stripPut(rule: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < rule.length) {
            val consumed = consumePut(rule, i)
            if (consumed > 0) {
                i += consumed
            } else {
                sb.append(rule[i])
                i++
            }
        }
        return sb.toString()
    }

    /** 命中 `@put:{…}` 时返回其长度，否则返回 -1。 */
    private fun consumePut(text: String, at: Int): Int {
        if (!text.regionMatches(at, PUT_PREFIX, 0, PUT_PREFIX.length, ignoreCase = true)) return -1
        val open = at + PUT_PREFIX.length
        val close = indexOfBalancedBrace(text, open)
        if (close < 0) return -1
        parsePutMap(text.substring(open, close + 1))
        return close + 1 - at
    }

    /**
     * 找与 `{` 平衡的 `}` 位置；找不到返回 -1。
     *
     * 需要跳过字符串字面量里的括号（`@put:{key:"a}b"}` 是合法写法），
     * 因此把「跳过引号区」抽成 [skipQuoted]，让主循环保持扁平。
     */
    private fun indexOfBalancedBrace(text: String, openIndex: Int): Int {
        if (openIndex >= text.length || text[openIndex] != '{') return -1
        var depth = 0
        var i = openIndex
        while (i < text.length) {
            i = when (val c = text[i]) {
                '\\' -> i + 2

                '\'', '"' -> skipQuoted(text, i)

                '{' -> {
                    depth++
                    i + 1
                }

                '}' -> {
                    depth--
                    if (depth == 0) return i
                    i + 1
                }

                else -> i + 1
            }
        }
        return -1
    }

    /** 返回引号串结束后的位置；到末尾仍未闭合则返回 [text] 长度。 */
    private fun skipQuoted(text: String, quoteIndex: Int): Int {
        val quote = text[quoteIndex]
        var i = quoteIndex + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i++
                quote -> return i + 1
            }
            i++
        }
        return i
    }

    private fun parsePutMap(putJson: String) {
        val body = putJson.trim().removeSurrounding("{", "}")
        body.split(',', '\n').forEach { entry ->
            val colon = entry.indexOf(':')
            if (colon <= 0) return@forEach
            val key = entry.substring(0, colon).trim().trim('"', '\'')
            val value = entry.substring(colon + 1).trim().trim('"', '\'')
            if (key.isNotEmpty()) putMap[key] = value
        }
    }

    /**
     * 切出 `@get:{key}`、`{{expr}}`、`$N` 三类片段。
     *
     * 按字符位置单遍推进 —— 旧实现用 `Pattern.matcher` 循环，
     * 遇到嵌套 `{{ {{a}} }}` 会出偏差。
     */
    private fun scanParts(rule: String): List<Part> {
        val parts = ArrayList<Part>()
        val literal = StringBuilder()
        var i = 0

        while (i < rule.length) {
            val consumed = consumeVariable(rule, i, parts, literal) ?: // @get:{key}
                consumeExpression(rule, i, parts, literal) ?: // {{expr}}
                consumeRegexGroup(rule, i, parts, literal) // $N

            if (consumed != null) {
                i += consumed
            } else {
                literal.append(rule[i])
                i++
            }
        }

        if (literal.isNotEmpty()) parts += Part.Literal(literal.toString())
        return parts.ifEmpty { listOf(Part.Literal("")) }
    }

    private fun flushLiteral(literal: StringBuilder, parts: MutableList<Part>) {
        if (literal.isNotEmpty()) {
            parts += Part.Literal(literal.toString())
            literal.clear()
        }
    }

    /** 命中 `@get:{key}` 时返回消耗长度，否则 null。 */
    private fun consumeVariable(rule: String, at: Int, parts: MutableList<Part>, literal: StringBuilder): Int? {
        if (!rule.regionMatches(at, GET_PREFIX, 0, GET_PREFIX.length, ignoreCase = true)) return null
        val open = at + GET_PREFIX.length
        val close = indexOfBalancedBrace(rule, open)
        if (close < 0) return null
        flushLiteral(literal, parts)
        parts += Part.Variable(rule.substring(open + 1, close))
        return close + 1 - at
    }

    /** 命中 `{{expr}}` 时返回消耗长度，否则 null。 */
    private fun consumeExpression(rule: String, at: Int, parts: MutableList<Part>, literal: StringBuilder): Int? {
        if (rule[at] == '{' && !rule.startsWith(EXPR_OPEN, at) &&
            (rule.startsWith("{$.", at) || rule.startsWith("{$[", at))
        ) {
            return consumeRuledExpression(rule, at, parts, literal)
        }
        if (!rule.startsWith(EXPR_OPEN, at)) return null
        val close = rule.indexOf(EXPR_CLOSE, at + EXPR_OPEN.length)
        if (close < 0) return null
        flushLiteral(literal, parts)
        val expr = rule.substring(at + EXPR_OPEN.length, close)
        parts += if (isRuleExpression(expr)) {
            Part.RuledExpression(expr)
        } else {
            Part.OneShotExpression(expr)
        }
        return close + EXPR_CLOSE.length - at
    }

    private fun consumeRuledExpression(rule: String, at: Int, parts: MutableList<Part>, literal: StringBuilder): Int? {
        val close = indexOfBalancedBrace(rule, at)
        if (close < 0) return null
        flushLiteral(literal, parts)
        parts += Part.RuledExpression(rule.substring(at + 1, close))
        return close + 1 - at
    }

    /** 命中 `$N` 时返回消耗长度，否则 null。 */
    private fun consumeRegexGroup(rule: String, at: Int, parts: MutableList<Part>, literal: StringBuilder): Int? {
        if (rule[at] != '$') return null
        var end = at + 1
        while (end < rule.length && end <= at + MAX_GROUP_DIGITS && rule[end].isDigit()) end++
        if (end == at + 1) return null
        flushLiteral(literal, parts)
        val literalText = rule.substring(at, end)
        parts += Part.RegexGroup(literalText.substring(1).toInt(), literalText)
        return end - at
    }

    /**
     * `{{}}` 里的内容是不是另一条书源规则。
     *
     * 判定与旧实现一致：以 `@`、`$.`、`$[`、`//` 开头视为规则，否则视为 JS 表达式。
     */
    private fun isRuleExpression(expr: String): Boolean {
        val e = expr.trim()
        return e.startsWith("@") || e.startsWith("$.") || e.startsWith("$[") || e.startsWith("//")
    }

    private companion object {
        const val AT_CSS = "@CSS:"
        const val AT_XPATH = "@XPath:"
        const val AT_JSON = "@Json:"
        const val AT_JS = "@js:"
        const val AT_WEB_JS = "@webjs:"
        const val AT_DOUBLE = "@@"
        const val PUT_PREFIX = "@put:"
        const val GET_PREFIX = "@get:"
        const val REPLACE_SEPARATOR = "##"
        const val EXPR_OPEN = "{{"
        const val EXPR_CLOSE = "}}"

        /** `$N` 最多两位数字（书源里没见过 100 个以上分组）。 */
        const val MAX_GROUP_DIGITS = 2

        // ## 分段的位置约定：rule##regex##replacement##(第四段存在=head only)
        const val IDX_RULE = 0
        const val IDX_REPLACE_REGEX = 1
        const val IDX_REPLACEMENT = 2
        const val IDX_REPLACE_FIRST = 3
    }
}

/** JS 求值结果转文本：整数 Double 不要输出 `.0`（旧实现专门处理过）。 */
internal fun Any?.toPlainString(): String = when (this) {
    null -> ""
    is String -> this
    is Double -> if (this % 1.0 == 0.0) String.format(java.util.Locale.ROOT, "%.0f", this) else toString()
    is Float -> if (this % 1.0f == 0.0f) String.format(java.util.Locale.ROOT, "%.0f", this) else toString()
    else -> toString()
}
