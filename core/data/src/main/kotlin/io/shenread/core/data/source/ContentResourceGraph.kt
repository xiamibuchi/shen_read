package io.shenread.core.data.source

import org.jsoup.Jsoup

/** Static resource discovery is separate from transport, and never executes page scripts. */
internal class ContentResourceGraph(private val full: Boolean) {
    val resources = linkedMapOf<String, String>()
    var partial = false
        private set
    private val visited = mutableSetOf<String>()
    fun next(): Map.Entry<String, String>? = resources.entries.firstOrNull { visited.add(it.key) }

    private fun add(base: String, value: String, kind: String) {
        if (value.isBlank() || value.startsWith("data:") || value.startsWith("#")) return
        val url = runCatching { ContentSourceParser.absolute(base, value).substringBefore('#') }.getOrNull()
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            partial = true
        } else if (resources.size < MAX_RESOURCES || url in resources) {
            resources.putIfAbsent(url, kind)
        } else {
            partial = true
        }
    }
    fun css(text: String, base: String) {
        CSS_URL.findAll(text).forEach { add(base, it.groupValues[1].trim(' ', '\'', '"'), "RESOURCE") }
        CSS_IMPORT.findAll(text).forEach { add(base, it.groupValues[1], "CSS") }
    }
    fun html(text: String, base: String) {
        val doc = Jsoup.parse(text, base)
        doc.select("img[src],img[data-src]").forEach {
            add(base, it.attr("src").ifBlank { it.attr("data-src") }, "IMAGE")
        }
        doc.select("[srcset]").forEach { element ->
            val values = element.attr("srcset")
            if (!values.trimStart().startsWith("data:")) {
                values.split(',').forEach { add(base, it.trim().substringBefore(' '), "IMAGE") }
            }
        }
        doc.select("video[poster]").forEach { add(base, it.attr("poster"), "IMAGE") }
        if (!full) {
            if (doc.select("script,link[rel=stylesheet],video,audio,iframe").isNotEmpty()) partial = true
            return
        }
        doc.select("script[src]").forEach {
            add(base, it.attr("src"), "SCRIPT")
            partial = true
        }
        if (doc.select("script:not([src])").any { it.data().isNotBlank() }) partial = true
        doc.select("link[rel=stylesheet][href]").forEach { add(base, it.attr("href"), "CSS") }
        doc.select("iframe[src]").forEach { add(base, it.attr("src"), "HTML") }
        doc.select("video[src],audio[src],source[src]").forEach { add(base, it.attr("src"), "MEDIA") }
        doc.select("style").forEach { css(it.data(), base) }
        doc.select("[style]").forEach { css(it.attr("style"), base) }
        if (doc.select("iframe[srcdoc],object,embed").isNotEmpty()) partial = true
    }
    private companion object {
        const val MAX_RESOURCES = 200
        val CSS_URL = Regex("""url\(\s*([^)]*)\)""", RegexOption.IGNORE_CASE)
        val CSS_IMPORT = Regex("""@import\s+['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
    }
}
