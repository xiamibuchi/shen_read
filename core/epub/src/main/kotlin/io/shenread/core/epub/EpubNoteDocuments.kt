@file:Suppress("MagicNumber")

package io.shenread.core.epub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.safety.Safelist
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.getOrElse
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import org.readium.r2.shared.util.use as useReadium

internal data class EpubNoteContent(val href: String, val html: String, val title: String, val semantic: Boolean)
internal class EpubNoteFailure(message: String) : IllegalArgumentException(message)

/** A closed, publication-relative resource namespace shared by the popup and its links. */
internal object EpubNoteUrls {
    const val ORIGIN = "https://shenread-note.invalid/"
    const val LINK_ORIGIN = "https://shenread-note-link.invalid/"

    // A different URL makes same-document fragments pass through WebViewClient as well.
    fun link(href: String): String = LINK_ORIGIN + URLEncoder.encode(href, "UTF-8")
    fun linkTarget(url: String): String? = runCatching {
        if (!url.startsWith(LINK_ORIGIN)) return null
        resolve("", URLDecoder.decode(url.removePrefix(LINK_ORIGIN), "UTF-8"))?.takeIf(::internal)
    }.getOrNull()
    fun absolute(href: String): String = URI(ORIGIN).resolve(href).toASCIIString()
    fun resolve(base: String, href: String): String? = runCatching {
        val uri = URI(absolute(base)).resolve(href)
        when {
            uri.scheme == "https" && uri.host == "shenread-note.invalid" && uri.userInfo == null &&
                uri.port == -1 && uri.rawQuery == null -> uri.toASCIIString().removePrefix(ORIGIN)

            uri.host == "shenread-note.invalid" -> null

            uri.scheme in setOf("http", "https", "mailto") -> uri.toASCIIString()

            else -> null
        }
    }.getOrNull()
    fun internal(href: String): Boolean = runCatching { URI(href).scheme == null }.getOrDefault(false)
}

internal class EpubNoteDocuments(
    private val publication: Publication,
    private val resourceHref: (String) -> String = { it },
) {
    suspend fun read(href: String): EpubNoteContent? = withContext(Dispatchers.IO) {
        val url = Url(resourceHref(href)) ?: return@withContext null
        val id = URI(href).fragment ?: return@withContext null
        val link = publication.linkWithHref(url.removeFragment()) ?: return@withContext null
        if (link.mediaType?.toString() !in setOf("text/html", "application/xhtml+xml")) return@withContext null
        val bytes = publication.get(link)?.useReadium {
            it.read(0L..MAX_DOCUMENT_BYTES).getOrElse {
                throw EpubNoteFailure("无法读取注释正文，请关闭弹层后重试")
            }
        } ?: return@withContext null
        if (bytes.size > MAX_DOCUMENT_BYTES) throw EpubNoteFailure("注释所在章节过大，暂时无法在弹层中打开")
        val document = bytes.inputStream().use { Jsoup.parse(it, null, EpubNoteUrls.absolute(href)) }
        val target = document.getElementById(id) ?: return@withContext null
        var root = target
        val semantic = (listOf(target) + target.parents().take(12)).firstOrNull(::isNote)
        if (semantic != null) {
            root = semantic
        } else if (target.tagName() == "a" && target.text().isBlank()) {
            root = target.parent() ?: target
        }
        val html = root.outerHtml()
        if (html.length > MAX_NOTE_CHARACTERS) throw EpubNoteFailure("这条注释过长，暂时无法在弹层中打开")
        EpubNoteContent(
            href,
            sanitize(html, href),
            root.attr("aria-label").take(80).ifBlank { "书内注释" },
            semantic != null,
        )
    }

    suspend fun asset(href: String): Pair<String, ByteArray>? = withContext(Dispatchers.IO) {
        val url = Url(href) ?: return@withContext null
        val link = publication.linkWithHref(url.removeFragment()) ?: return@withContext null
        val type = link.mediaType?.toString().orEmpty()
        if (!type.startsWith("image/")) return@withContext null
        val bytes =
            publication.get(link)?.useReadium { it.read(0L..MAX_ASSET_BYTES).getOrElse { return@withContext null } }
                ?: return@withContext null
        if (bytes.size > MAX_ASSET_BYTES) return@withContext null
        type to bytes
    }

    companion object {
        private const val MAX_DOCUMENT_BYTES = 2 * 1024 * 1024
        private const val MAX_NOTE_CHARACTERS = 128 * 1024
        private const val MAX_ASSET_BYTES = 4 * 1024 * 1024

        internal fun isNote(element: Element): Boolean {
            val types = element.attr("epub:type").split(' ', '\n', '\t', '\r')
            val roles = element.attr("role").split(' ', '\n', '\t', '\r')
            return types.any { it in setOf("footnote", "endnote", "rearnote") } ||
                roles.any { it in setOf("doc-footnote", "doc-endnote") } ||
                element.classNames().any { it.lowercase() in setOf("footnote", "endnote") }
        }

        internal fun sanitize(html: String, href: String): String {
            val document = Jsoup.parseBodyFragment(html, EpubNoteUrls.absolute(href))
            document.select("script,style,iframe,object,embed,form,input,button").remove()
            document.select("a[href]").forEach { node ->
                val resolved = EpubNoteUrls.resolve(href, node.attr("href"))
                if (resolved == null) {
                    node.removeAttr("href")
                } else {
                    node.attr(
                        "href",
                        if (EpubNoteUrls.internal(resolved)) EpubNoteUrls.link(resolved) else resolved,
                    )
                }
            }
            document.select("img").forEach { node ->
                val resolved = EpubNoteUrls.resolve(href, node.attr("src"))
                if (resolved == null || !EpubNoteUrls.internal(resolved)) {
                    node.replaceWith(
                        org.jsoup.nodes.TextNode(node.attr("alt").ifBlank { "[外部图片]" }),
                    )
                } else {
                    node.attr("src", EpubNoteUrls.absolute(resolved))
                }
            }
            val allowed = Safelist.relaxed().addTags(
                "ruby", "rb", "rt", "rp", "section", "aside",
                "figure", "figcaption", "small", "sup", "sub", "abbr",
            )
                .addAttributes(":all", "id", "dir", "lang")
                .addAttributes("td", "colspan", "rowspan").addAttributes("th", "colspan", "rowspan", "scope")
                .addAttributes("ol", "start").addAttributes("li", "value").addAttributes("abbr", "title")
            val safe = Jsoup.parseBodyFragment(Jsoup.clean(document.body().html(), allowed))
            safe.select("table,pre").forEach { node -> node.wrap("<div class='reader-note-scroll'></div>") }
            return safe.body().html()
        }
    }
}
