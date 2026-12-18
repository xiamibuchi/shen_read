package io.shenread.engine.grammar

import org.jsoup.nodes.Element
import org.jsoup.select.Collector
import org.jsoup.select.Evaluator

/**
 * CSS 规则的统一解析器。
 *
 * ## 为什么要有这一个类
 *
 * 这套语法最初是「哪里不通补哪里」：前缀识别在 [SourceRule]、管道切分在 [RuleSplitter]、
 * 索引在零散的字符串扫描里、`@` 链在求值器里 —— 四处各自扫字符串，边界互相不知道。
 * 结果是每补一个特性就要在多个地方对齐，而且容易互相踩（例如 `!` 到底是「选」还是「排除」）。
 *
 * 这里把它收成一个**单遍解析器**，按 [rule-grammar.ebnf] 的
 * `Chain = Atom ('@' Atom)*` / `Atom = [TypePrefix '.'] Selector [Index]`
 * 产出显式的 [Atom] 列表，求值侧只消费 AST，不再扫字符串。
 *
 * ## 支持的全部写法（均来自真实书源统计）
 *
 * ```
 *   tag.a.0          class.list.-1        id.info          text.作者      children.2
 *   tag.a[0]         a[-1]                span[0:2]        li[!0]        p.1:2
 *   tag.dd.1@tag.a.-1@text
 * ```
 */
object CssRuleParser {

    /** 类型前缀，对应 `beforeRule` 的第一段。 */
    enum class TypePrefix { TAG, CLASS, ID, TEXT, CHILDREN, NONE }

    /** 单个索引或区间。 */
    sealed interface IndexSpec {
        data class Single(val index: Int) : IndexSpec

        /** `start:end:step`，任一端可省略。 */
        data class Range(val start: Int?, val end: Int?, val step: Int?) : IndexSpec
    }

    data class Index(val specs: List<IndexSpec>, val exclude: Boolean)

    /** `Atom = [TypePrefix '.'] Selector [Index]` */
    data class Atom(
        val prefix: TypePrefix,
        /** 前缀之后的选择器文本；`NONE` 时是完整 jsoup 选择器。 */
        val selector: String,
        val index: Index?,
    )

    // ────────────────────────────────────────────────────────────

    /**
     * 解析一条 Segment 的 `Chain` 部分（不含 `##` 替换段与管道）。
     *
     * `@` 的切分必须尊重方括号，否则 `a[href@x]` 会被切坏。
     */
    fun parseChain(segment: String): List<Atom> {
        val text = segment.trim()
        if (text.isEmpty()) return emptyList()

        val atoms = ArrayList<Atom>()
        val buffer = StringBuilder()
        var bracketDepth = 0
        var cursor = 0
        while (cursor < text.length) {
            val ch = text[cursor]
            when {
                ch == '[' -> {
                    bracketDepth++
                    buffer.append(ch)
                }

                ch == ']' -> {
                    if (bracketDepth > 0) bracketDepth--
                    buffer.append(ch)
                }

                ch == '@' && bracketDepth == 0 -> {
                    atoms += parseAtom(buffer.toString())
                    buffer.clear()
                }

                else -> buffer.append(ch)
            }
            cursor++
        }
        atoms += parseAtom(buffer.toString())
        return atoms.filterNot { it.selector.isEmpty() && it.prefix == TypePrefix.NONE }
    }

    /** `Atom = [TypePrefix '.'] Selector [Index]` */
    fun parseAtom(raw: String): Atom {
        val text = raw.trim()
        if (text.isEmpty()) return Atom(TypePrefix.NONE, "", null)

        val (body, index) = splitIndex(text)
        val (prefix, selector) = splitPrefix(body)
        return Atom(prefix, selector, index)
    }

    private fun splitPrefix(text: String): Pair<TypePrefix, String> {
        val dot = text.indexOf('.')
        val head = if (dot > 0) text.substring(0, dot) else ""
        val prefix = when (head) {
            "tag" -> TypePrefix.TAG
            "class" -> TypePrefix.CLASS
            "id" -> TypePrefix.ID
            "text" -> TypePrefix.TEXT
            "children" -> TypePrefix.CHILDREN
            else -> return TypePrefix.NONE to text
        }
        // 与旧实现一致：只取第一个点之后的**一段**（`split(".")[1]`）。
        // 例：`tag.a.下一章` 取 `a`，后面的 `.下一章` 被丢弃 ——
        // 书源作者把中文说明写进选择器时就是靠这个行为"容错"的。
        val rest = if (dot >= 0) text.substring(dot + 1).substringBefore('.') else ""
        return prefix to rest
    }

    /**
     * 剥离尾部索引。
     *
     * 只有「紧贴结尾、且整体能被解释为索引」时才剥离；
     * 否则整段留给 jsoup（例如 `a[href]` 是属性选择器，不是索引）。
     */
    private fun splitIndex(text: String): Pair<String, Index?> {
        if (text.endsWith(']')) {
            val open = text.lastIndexOf('[')
            if (open >= 0) {
                val inside = text.substring(open + 1, text.length - 1)
                parseBracket(inside)?.let { index ->
                    return text.substring(0, open).trim() to index
                }
            }
            return text to null
        }
        return parseDotIndex(text)
    }

    /**
     * 点号式：`tag.a.0`、`class.x.-1`、`p.1:2`、`p!-1:-2:-3`。
     *
     * `:` 是同级多索引分隔符，可连续出现；`.` 和 `!` 终止扫描并确定 choose/exclude。
     */
    private fun parseDotIndex(text: String): Pair<String, Index?> {
        val digits = StringBuilder()
        var negative = false
        val specs = ArrayList<IndexSpec>()
        var cursor = text.length - 1
        var terminator: Char? = null

        while (cursor >= 0 && terminator == null) {
            val ch = text[cursor]
            val isTerminator = ch == EXCLUDE || ch == SEPARATOR_INDEX
            when {
                ch == ' ' -> Unit

                ch in '0'..'9' -> digits.insert(0, ch)

                ch == '-' -> negative = true

                ch == RANGE_SEPARATOR || isTerminator -> {
                    if (digits.isEmpty()) return text to null
                    val value = digits.toString().toInt()
                    specs += IndexSpec.Single(if (negative) -value else value)
                    digits.clear()
                    negative = false
                    if (isTerminator) terminator = ch
                }

                else -> return text to null
            }
            if (terminator == null) cursor--
        }

        if (terminator == null) return text to null
        val body = text.substring(0, cursor).trim()
        val index = Index(specs.asReversed(), terminator == EXCLUDE)
        return body to index
    }

    /**
     * 方括号式：`[0]`、`[-1]`、`[0:2]`、`[0:2:2]`、`[!0,2]`。
     *
     * 返回 null 表示括号里不是索引（如属性选择器 `[href]`），整段应交还 jsoup。
     */
    private fun parseBracket(inside: String): Index? {
        var body = inside.trim()
        if (body.isEmpty()) return null

        val exclude = body.startsWith(EXCLUDE)
        if (exclude) body = body.substring(1).trim()

        val specs = ArrayList<IndexSpec>()
        for (rawToken in body.split(COMMA)) {
            val token = rawToken.trim()
            if (token.isEmpty()) continue
            if (token.contains(RANGE_SEPARATOR)) {
                val parts = token.split(RANGE_SEPARATOR)
                val start = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val end = parts.getOrNull(1)?.trim()?.toIntOrNull()
                val step = parts.getOrNull(2)?.trim()?.toIntOrNull()
                if (start == null && end == null && step == null) return null
                specs += IndexSpec.Range(start, end, step)
            } else {
                val value = token.toIntOrNull() ?: return null
                specs += IndexSpec.Single(value)
            }
        }
        return if (specs.isEmpty()) null else Index(specs, exclude)
    }

    // ── 求值 ────────────────────────────────────────────────────

    /** 按前缀取候选元素。 */
    fun select(root: Element, atom: Atom): List<Element> {
        val selector = atom.selector
        return when (atom.prefix) {
            TypePrefix.CHILDREN -> root.children()

            TypePrefix.CLASS ->
                if (selector.isBlank()) root.children() else root.getElementsByClass(selector)

            TypePrefix.TAG ->
                if (selector.isBlank()) root.children() else root.getElementsByTag(selector)

            TypePrefix.ID ->
                if (selector.isBlank()) root.children() else Collector.collect(Evaluator.Id(selector), root)

            TypePrefix.TEXT ->
                if (selector.isBlank()) root.children() else root.getElementsContainingOwnText(selector)

            TypePrefix.NONE -> if (selector.isBlank()) root.children() else root.select(selector)
        }
    }

    /**
     * 应用索引。
     *
     * 越界规则与旧实现一致：正数越界丢弃，负数转 `len + index`，转换后仍越界则丢弃。
     */
    fun applyIndex(elements: List<Element>, index: Index?): List<Element> {
        if (index == null || index.specs.isEmpty()) return elements
        val size = elements.size

        if (index.exclude) {
            val excluded = resolve(index.specs, size).toSet()
            return elements.filterIndexed { i, _ -> i !in excluded }
        }

        val picked = LinkedHashSet<Element>()
        for (i in resolve(index.specs, size)) {
            if (i in 0 until size) picked.add(elements[i])
        }
        return picked.toList()
    }

    private fun resolve(specs: List<IndexSpec>, size: Int): List<Int> {
        val out = ArrayList<Int>()
        for (spec in specs) {
            when (spec) {
                is IndexSpec.Single -> {
                    val resolved = if (spec.index < 0) size + spec.index else spec.index
                    if (resolved in 0 until size) out += resolved
                }

                is IndexSpec.Range -> out += expand(spec, size)
            }
        }
        return out
    }

    /**
     * 展开区间。
     *
     * **两端同侧越界时整个区间作废**（返回空），只有单端越界才裁剪 ——
     * 用「一律裁剪」会让 `p[-2:-3]` 错误地选中第 0 个元素（differential 抓到的差异）。
     */
    private fun expand(range: IndexSpec.Range, size: Int): List<Int> {
        if (size == 0) return emptyList()
        var start = range.start ?: 0
        var end = range.end ?: (size - 1)
        if (start < 0) start += size
        if (end < 0) end += size
        if ((start < 0 && end < 0) || (start >= size && end >= size)) return emptyList()
        start = start.coerceIn(0, size - 1)
        end = end.coerceIn(0, size - 1)

        val step = range.step?.takeIf { it != 0 } ?: DEFAULT_STEP
        return if (step > 0) {
            if (start > end) emptyList() else (start..end step step).toList()
        } else {
            if (start < end) emptyList() else (start downTo end step -step).toList()
        }
    }

    private const val EXCLUDE = '!'
    private const val SEPARATOR_INDEX = '.'
    private const val RANGE_SEPARATOR = ':'
    private const val COMMA = ','
    private const val DEFAULT_STEP = 1
}
