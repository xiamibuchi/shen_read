package io.shenread.core.common.text

/**
 * 正文净化。
 *
 * 书源取回来的「正文」经常夹着一堆和书本身无关的东西：
 * `<p>`、`<br>`、`&nbsp;`、HTML 注释、广告用的 `<div>`。
 * 直接丢给阅读器会出现「整章挤成一行」或「满屏 &nbsp;」。
 *
 * 处理管线移植自旧版阅读器 的 `HtmlFormatter`（行为逐条对齐）：
 *
 * | 输入 | 输出 |
 * |---|---|
 * | `(&nbsp;)+` | 一个空格 |
 * | `&ensp;` / `&emsp;` | 一个空格 |
 * | `&thinsp;` / `&zwnj;` / `&zwj;` / U+2009 / U+200C / U+200D | 删除（不可见字符） |
 * | `</?(div\|p\|br\|hr\|h\d\|article\|dd\|dl)…>` | **换行**（块级边界） |
 * | `<!--…-->` | 删除 |
 * | 其余所有标签 | 删除 |
 * | `\s*\n+\s*` | 换行 + 段落缩进「　　」 |
 *
 * 注意 `<p>` 是**换成换行**而不是删掉 —— 删掉会让整章黏成一坨。
 */
object HtmlFormatter {

    /** 默认缩进：两个全角空格，中文排版惯例。 */
    const val DEFAULT_INDENT = "　　"

    private val NBSP = Regex("(&nbsp;)+")
    private val ESP = Regex("(&ensp;|&emsp;)")
    private val NO_PRINT = Regex("(&thinsp;|&zwnj;|&zwj;|\u2009|\u200C|\u200D)")

    /** 块级标签：它们代表段落边界，要换成换行。 */
    private val WRAP_HTML = Regex("</?(?:div|p|br|hr|h\\d|article|dd|dl)[^>]*>")

    private val COMMENT = Regex("<!--[^>]*-->")

    /** 所有标签（不含 img，为将来支持图文保留）。 */
    private val OTHER_HTML = Regex("</?[a-zA-Z]+(?=[ >])[^<>]*>")

    private val INDENT_INNER = Regex("""\s*\n+\s*""")
    private val INDENT_START = Regex("^[\\n\\s]+")
    private val TRAILING = Regex("[\\n\\s]+$")

    /**
     * 正文净化。
     *
     * @param decodeEntities 是否对 HTML 实体做通用解码（默认开启）。
     *   规则走 `@text` 时 jsoup 已经解码过一次；但 `@html` / `@js:` / `@webjs:`
     *   返回的字符串里 `&hellip;` `&quot;` `&#39;` 这些会原样出现，
     *   不做通用解码就只能靠用户自己写替换规则。
     */
    fun format(html: String?, decodeEntities: Boolean = true, indent: String = DEFAULT_INDENT): String =
        formatText(html, decodeEntities, indent)

    /** 简介净化：同样净化，但不缩进（简介通常一两行，缩进反而难看）。 */
    fun formatIntro(html: String?, decodeEntities: Boolean = true): String =
        formatText(html, decodeEntities, indent = "")

    /**
     * 净化并切分段落。
     *
     * **不在这里加段落缩进**：缩进属于排版，用户可能随时改（全角两个空格、
     * 空串、制表符……）。烘进正文会让「改缩进」必须重新抓取整章。
     * 缩进由阅读器在渲染前按当前设置统一添加。
     */
    private fun formatText(html: String?, decodeEntities: Boolean, indent: String): String {
        html ?: return ""
        val stripped = normalizeEscapedLineBreaks(html)
            .replace(NBSP, " ")
            .replace(ESP, " ")
            .replace(NO_PRINT, "")
            .replace(WRAP_HTML, "\n")
            .replace(COMMENT, "")
            .replace(OTHER_HTML, "")
            .let { if (decodeEntities) decodeAllEntities(it) else it }
            .replace(INDENT_START, "")
            .replace(TRAILING, "")

        val body = stripped.replace(INDENT_INNER, "\n" + indent)
        if (body.isEmpty() || indent.isEmpty()) return body
        return indent + body
    }

    /**
     * 通用实体解码。
     *
     * 覆盖 `&name;` / `&#123;` / `&#x1F600;` 三种写法，用 jsoup 的 HTML5 实体表
     * （2000+ 条），比手写一张表可靠。解不了的实体原样保留，不会丢内容。
     */
    private fun decodeAllEntities(text: String): String {
        if (!text.contains('&')) return text
        return runCatching { org.jsoup.parser.Parser.unescapeEntities(text, false) }
            .getOrDefault(text)
    }

    /**
     * 有些站点把换行写成字面量 `\n`（两个字符）而不是真正的换行，
     * 不还原的话整章会显示成一行带 `\n` 的文本。
     */
    private fun normalizeEscapedLineBreaks(text: String): String = text
        .replace("\\r\\n", "\n")
        .replace("\\n", "\n")
        .replace("\\r", "\n")
}
