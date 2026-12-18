package io.shenread.engine.evaluate

import io.shenread.engine.grammar.CssRuleParser
import io.shenread.engine.grammar.RuleSplitter
import org.jsoup.nodes.Element

/**
 * CSS 规则求值（jsoup）。
 *
 * 支持 `@` 链式查询：`div.post@href`、`a@text`、`p@html`、`div@all`。
 *
 * 属性取值语义与旧实现逐一对应（`AnalyzeByJSoup.getResultLast`）：
 * - `text`      合并子节点文本
 * - `textNodes` 只取直接文本节点，多段以换行连接
 * - `ownText`   排除子元素后的文本
 * - `html`      inner HTML，**先移除 script/style**
 * - `all`       outer HTML
 * - 其它        按属性名取，且同一结果集内**去重**
 */
object CssRule {

    /**
     * 取列表节点（不做属性提取）。
     *
     * 列表规则（搜索结果的 `bookList`、目录的 `chapterList`）用它拿到每一项节点，
     * 再由调用方对每一项单独套子规则。
     */
    fun selectAll(root: Element, rule: String): List<Element> {
        val atoms = CssRuleParser.parseChain(rule)
        if (atoms.isEmpty()) return emptyList()
        var current = listOf(root)
        for (atom in atoms) {
            current = current.flatMap { selectQuietly(it, atom) }
        }
        return current
    }

    fun select(root: Element, rule: String): List<Element> {
        if (rule.isBlank()) return listOf(root)
        return root.select(rule).toList()
    }

    fun evaluate(root: Element, rule: String): List<String> {
        // 整条规则为空 = 「取当前元素的文本」，这是书源里的既定语义
        if (rule.isBlank()) return listOf(root.text()).filter { it.isNotEmpty() }

        val segments = RuleSplitter.split(rule)
        return PipeCombinator.combine(segments.segments, segments.operator) { segment ->
            // 管道中的空段（如 `a@text||` 尾随空串）必须视为「无结果」。
            // 若当成「取整篇文本」，`||` 会在第一个空段就命中并返回整个文档 —— 被 differential 抓到过。
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) emptyList() else evaluateSingle(root, trimmed)
        }
    }

    private fun evaluateSingle(root: Element, segment: String): List<String> {
        if (segment.isEmpty()) return emptyList()

        // 链与原子都在 CssRuleParser 里解析成 AST，这里只做求值
        val atoms = CssRuleParser.parseChain(segment)
        if (atoms.isEmpty()) return emptyList()

        var current = listOf(root)
        for (i in 0 until atoms.lastIndex) {
            val atom = atoms[i]
            current = current.flatMap { selectQuietly(it, atom) }
        }
        if (current.isEmpty()) return emptyList()

        val lastAtom = atoms.last()
        // 最后一个原子的 selector 若为空（如 `a@text` 里的 `text`），它是属性名而非选择器
        val targets = if (lastAtom.prefix == CssRuleParser.TypePrefix.NONE && lastAtom.index == null) {
            current
        } else {
            current.flatMap { selectQuietly(it, lastAtom) }
        }
        if (targets.isEmpty()) return emptyList()

        val attribute = if (lastAtom.prefix == CssRuleParser.TypePrefix.NONE && lastAtom.index == null) {
            lastAtom.selector
        } else {
            ""
        }
        return extract(targets, attribute)
    }

    /**
     * 选择失败时降级为空列表。
     *
     * 书源里确实存在把 URL 当 CSS 写进规则的情况（语料里有一条 `https://...`），
     * jsoup 会抛 `SelectorParseException`。旧实现直接抛给上层，
     * 这里降级为空 —— 单条坏规则不该让整次解析失败。
     */
    private fun selectQuietly(root: Element, atom: CssRuleParser.Atom): List<Element> =
        runCatching { CssRuleParser.applyIndex(CssRuleParser.select(root, atom), atom.index) }
            .getOrDefault(emptyList())

    /** jsoup `Elements.outerHtml()` 的多元素分隔符。 */
    private const val HTML_SEPARATOR = "\n"

    private fun extract(elements: List<Element>, attribute: String): List<String> {
        val out = ArrayList<String>()
        when (attribute) {
            "text" -> elements.forEach { e ->
                e.text().takeIf { it.isNotEmpty() }?.let(out::add)
            }

            "textNodes" -> elements.forEach { e ->
                val parts = e.textNodes().map { it.text().trim() }.filter { it.isNotEmpty() }
                if (parts.isNotEmpty()) out += parts.joinToString("\n")
            }

            "ownText" -> elements.forEach { e ->
                e.ownText().takeIf { it.isNotEmpty() }?.let(out::add)
            }

            "html" -> {
                // 旧实现在原 Elements 上直接 select(...).remove()，会改动调用方 DOM；
                // 这里先克隆，避免污染后续求值 —— 属于修正而非行为变更。
                val clone = elements.map { it.clone() }
                clone.forEach {
                    it.select("script, style").remove()
                }
                // jsoup 的 Elements.outerHtml() 在多元素之间插入 "\n"，
                // 用空串连接会在「一个选择器命中多个元素」时与旧实现不一致
                val html = clone.joinToString(HTML_SEPARATOR) { it.outerHtml() }
                if (html.isNotEmpty()) out += html
            }

            "all" -> {
                val html = elements.joinToString(HTML_SEPARATOR) { it.outerHtml() }
                if (html.isNotEmpty()) out += html
            }

            else -> elements.forEach { e ->
                val value = e.attr(attribute)
                if (value.isNotBlank() && value !in out) out += value
            }
        }
        return out
    }
}
