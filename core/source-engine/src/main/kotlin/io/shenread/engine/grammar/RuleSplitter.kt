package io.shenread.engine.grammar

/**
 * 规则切分器。
 *
 * 旧实现用 `RuleAnalyzer`（398 行手写状态机）做同样的事，但它把「切分」和
 * 「内嵌规则替换」混在一起。这里拆成纯函数，可离线单测。
 *
 * 兼容性要点（严格对齐旧行为）：
 * 1. 分隔符 `&&` `||` `%%` **在 `[]`、`()` 内部不切分** ——
 *    否则 CSS 属性选择器 `a[href*="x"]` 与 XPath 谓词 `//a[text()="b"]` 会被切坏。
 * 2. 同一表达式以**先出现的那个**操作符为准，其它操作符当普通文本保留。
 *    旧实现只用一个 `elementsType` 记录首次匹配，行为就是这么定义的。
 * 3. 反斜杠转义的字符不参与括号计数。
 */
internal object RuleSplitter {

    private val OPERATORS = arrayOf("&&", "||", "%%")

    data class Result(
        val segments: List<String>,
        /** 本次切分使用的操作符；未出现操作符时为 null。 */
        val operator: String?,
    )

    fun split(expr: String): Result {
        val positions = scanOperators(expr)
        if (positions.isEmpty()) return Result(listOf(expr), null)

        val operator = positions.first().second
        val cuts = positions.filter { it.second == operator }.map { it.first }

        val segments = ArrayList<String>(cuts.size + 1)
        var start = 0
        for (cut in cuts) {
            segments += expr.substring(start, cut)
            start = cut + operator.length
        }
        segments += expr.substring(start)

        return Result(segments, operator)
    }

    /** 返回所有位于括号外的操作符出现位置（索引 to 操作符）。 */
    private fun scanOperators(expr: String): List<Pair<Int, String>> {
        val found = ArrayList<Pair<Int, String>>()
        var bracketDepth = 0
        var parenDepth = 0
        var i = 0

        while (i < expr.length) {
            val c = expr[i]
            when {
                c == '\\' -> i++

                // 跳过被转义的下一个字符
                c == '[' -> bracketDepth++

                c == ']' -> if (bracketDepth > 0) bracketDepth--

                c == '(' -> parenDepth++

                c == ')' -> if (parenDepth > 0) parenDepth--

                bracketDepth == 0 && parenDepth == 0 -> {
                    val matched = OPERATORS.firstOrNull { expr.startsWith(it, i) }
                    if (matched != null) {
                        found += i to matched
                        i += matched.length - 1
                    }
                }
            }
            i++
        }
        return found
    }

    /** 按单个字符切分且尊重括号 —— 用于 `@` 链式规则。 */
    fun splitChar(expr: String, delimiter: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var bracketDepth = 0
        var parenDepth = 0
        var i = 0
        while (i < expr.length) {
            val c = expr[i]
            when {
                c == '\\' && i + 1 < expr.length -> {
                    sb.append(c).append(expr[i + 1])
                    i++
                }

                c == '[' -> {
                    bracketDepth++
                    sb.append(c)
                }

                c == ']' -> {
                    if (bracketDepth > 0) bracketDepth--
                    sb.append(c)
                }

                c == '(' -> {
                    parenDepth++
                    sb.append(c)
                }

                c == ')' -> {
                    if (parenDepth > 0) parenDepth--
                    sb.append(c)
                }

                c == delimiter && bracketDepth == 0 && parenDepth == 0 -> {
                    out += sb.toString()
                    sb.clear()
                }

                else -> sb.append(c)
            }
            i++
        }
        out += sb.toString()
        return out
    }
}
