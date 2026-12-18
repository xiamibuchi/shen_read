package io.shenread.core.data.source

import io.shenread.core.model.source.ArticlePage
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.engine.url.HttpResult
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/** RSS/Atom field names are namespace-independent; entry state is never shared between items. */
internal object ContentFeedParser {
    fun parse(source: ContentSource, response: HttpResult): ArticlePage {
        val document = Jsoup.parse(response.body.orEmpty(), response.finalUrl, Parser.xmlParser())
        val type = com.google.gson.JsonParser.parseString(source.rawJson).asJsonObject.number("type")
        val articles = document.getAllElements().filter { it.local() in setOf("item", "entry") }
            .mapNotNull { article(source, response.finalUrl, it, type) }.distinctBy { it.id }
        val next = document.getAllElements().firstOrNull {
            it.local() == "link" && it.attr("rel") == "next" && it.hasAttr("href") &&
                it.parents().none { parent -> parent.local() in setOf("entry", "item") }
        }?.let { ContentSourceParser.absolute(it.base(response.finalUrl), it.attr("href")) }
        return ArticlePage(articles, next)
    }

    private fun article(source: ContentSource, fallback: String, item: Element, type: Int): SubscriptionArticle? {
        val links = item.children().filter { it.local() == "link" }
        val node = links.firstOrNull(::alternate) ?: links.firstOrNull { it.attr("href").isBlank() }
        val link = node?.attr("href")?.takeIf(String::isNotBlank) ?: node?.text()
            ?: item.field("guid")?.takeUnless { it.attr("isPermaLink") == "false" }?.text()
        if (link.isNullOrBlank()) return null
        val url = ContentSourceParser.absolute(node?.base(fallback) ?: item.base(fallback), link)
        val body = item.field("encoded", "content")?.takeUnless { it.hasAttr("url") }?.htmlValue()
        val description = item.field("description", "summary")?.htmlValue().orEmpty()
        val media = item.getAllElements().filter { node ->
            node.local() in setOf("enclosure", "content") && node.hasAttr("url") &&
                (node.attr("type").startsWith("video/") || node.attr("type").startsWith("audio/"))
        }.joinToString("") { node ->
            val tag = if (node.attr("type").startsWith("video/")) "video" else "audio"
            val url = ContentSourceParser.absolute(node.base(fallback), node.attr("url"))
            org.jsoup.nodes.Element(tag).attr("controls", "").attr("src", url).outerHtml()
        }
        val image = item.getAllElements().firstOrNull(::isImage)?.attr("url")
            ?: Jsoup.parseBodyFragment(body ?: description).selectFirst("img[src]")?.attr("src")
        return SubscriptionArticle(
            ContentSourceParser.key(source.sourceUrl, url),
            source.sourceUrl,
            item.field("title")?.text().orEmpty().ifBlank { url },
            url,
            Jsoup.parseBodyFragment(description).text(),
            image = image?.let { ContentSourceParser.absolute(item.base(fallback), it) },
            pubDate = item.field("pubdate", "published", "updated", "date")?.text(),
            content = if (media.isEmpty()) body else body.orEmpty().ifBlank { description } + media,
            type = type,
        )
    }

    private fun alternate(link: Element): Boolean = link.attr("rel").ifBlank { "alternate" } == "alternate" &&
        link.attr("type").let { it.isBlank() || it in setOf("text/html", "application/xhtml+xml") }

    private fun isImage(element: Element): Boolean = element.hasAttr("url") &&
        (
            element.local() == "thumbnail" ||
                (element.local() in setOf("enclosure", "content") && element.attr("type").startsWith("image/"))
            )

    private fun Element.local() = tagName().substringAfter(':').lowercase()
    private fun Element.field(vararg names: String) = children().firstOrNull { it.local() in names }
    private fun Element.htmlValue(): String = if (children().isNotEmpty()) html() else wholeText()
    private fun Element.base(fallback: String): String {
        var base = fallback
        (parents().reversed() + this).forEach { element ->
            element.attr("xml:base").takeIf(String::isNotBlank)?.let { base = ContentSourceParser.absolute(base, it) }
        }
        return base
    }
}
