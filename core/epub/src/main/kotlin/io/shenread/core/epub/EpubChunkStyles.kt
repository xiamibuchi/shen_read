package io.shenread.core.epub

import org.jsoup.nodes.Element
import java.net.URI
import java.util.zip.ZipFile

/** Structural sibling selectors and positioned layouts cannot be preserved by resource boundaries. */
internal class EpubChunkStyles(private val zip: ZipFile) {
    fun safeHead(head: Element, href: String): Boolean {
        if (head.select("script").isNotEmpty()) return false
        if (head.select("style").any { !safeCss(it.data()) }) return false
        val visited = mutableSetOf<String>()
        return head.select("link[rel~=stylesheet][href]").all { link ->
            stylesheet(URI(href).resolve(link.attr("href")), visited)
        }
    }

    private fun stylesheet(uri: URI, visited: MutableSet<String>): Boolean {
        if (uri.isAbsolute || uri.rawAuthority != null || uri.path == null) return false
        val path = uri.path.removePrefix("/")
        if (!visited.add(path)) return true
        if (visited.size > MAX_STYLESHEETS) return false
        val entry = zip.getEntry(path) ?: return false
        if (entry.size !in 0..MAX_STYLE_BYTES) return false
        val css = zip.getInputStream(entry).use { it.readEpubPrefix(MAX_STYLE_BYTES.toInt() + 1) }
        if (css.size > MAX_STYLE_BYTES) return false
        val text = css.toString(Charsets.ISO_8859_1)
        if (!safeCss(text)) return false
        val imports = IMPORT.findAll(text).toList()
        if (Regex("@import", RegexOption.IGNORE_CASE).findAll(text).count() != imports.size) return false
        return imports.all { stylesheet(uri.resolve(it.groupValues[1]), visited) }
    }

    companion object {
        private const val MAX_STYLE_BYTES = 2L * 1024 * 1024
        private const val MAX_STYLESHEETS = 32
        private val COMMENTS = Regex("""/\*[\s\S]*?\*/""")
        private val HEADERS = Regex("""([^{}]+)\{""")
        private val STRUCTURAL = Regex(
            """:(?:nth-|first-|last-|only-|empty\b|has\s*\()|\[\s*id\s*\]|[+~]""",
            RegexOption.IGNORE_CASE,
        )
        private val POSITIONED = Regex(
            """(?:position\s*:\s*(?:absolute|fixed)|display\s*:\s*(?:inline-)?(?:flex|grid)|float\s*:\s*(?:left|right|inline-))""",
            RegexOption.IGNORE_CASE,
        )
        private val IMPORT = Regex("""@import\s+(?:url\(\s*)?['"]?([^'"\s);]+)""", RegexOption.IGNORE_CASE)

        fun safeCss(css: String): Boolean {
            val source = COMMENTS.replace(css, "")
            return !POSITIONED.containsMatchIn(source) &&
                HEADERS.findAll(source).none { STRUCTURAL.containsMatchIn(it.groupValues[1]) }
        }
    }
}
