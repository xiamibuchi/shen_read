package io.shenread.engine.evaluate

import io.shenread.engine.grammar.RuleSplitter
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Elements
import org.seimicrawler.xpath.JXDocument

/**
 * XPath 规则求值。
 *
 * 使用 JsoupXpath（`org.seimicrawler.xpath.JXDocument`）——
 * 与旧实现同一个库、同一套 XPath 方言，这是兼容性的关键。
 *
 * 旧实现对残缺 HTML 做了补壳（`</td>` 包 `<tr>`、`</tr>` 包 `<table>`），
 * 因为不少书源站直接返回表格片段，jsoup 解析后结构会变。这个补壳必须保留。
 */
object XPathRule {

    fun documentOf(content: Any?): JXDocument = when (content) {
        is JXDocument -> content
        is Document -> JXDocument.create(content)
        is Element -> JXDocument.create(Elements(content))
        is Elements -> JXDocument.create(content)
        else -> JXDocument.create(parseFragment(content?.toString().orEmpty()))
    }

    private fun parseFragment(html: String): Document {
        val wrapped = when {
            html.endsWith("</td>") -> "<tr>$html</tr>"
            html.endsWith("</tr>") || html.endsWith("</tbody>") -> "<table>$html</table>"
            else -> html
        }
        return org.jsoup.Jsoup.parse(wrapped)
    }

    fun evaluate(content: Any?, rule: String): List<String> {
        val document = documentOf(content)
        val segments = RuleSplitter.split(rule)
        return PipeCombinator.combine(segments.segments, segments.operator) { segment ->
            readOnce(document, segment.trim())
        }
    }

    private fun readOnce(document: JXDocument, xpath: String): List<String> {
        if (xpath.isEmpty()) return emptyList()
        return runCatching {
            document.selN(xpath).mapNotNull { node ->
                node.asString()?.takeIf { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
    }
}
