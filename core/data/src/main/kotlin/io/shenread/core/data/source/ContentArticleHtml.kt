package io.shenread.core.data.source

import io.shenread.core.model.source.SubscriptionArticle

internal object ContentArticleHtml {
    fun body(article: SubscriptionArticle): String {
        val raw = article.content.orEmpty()
        return when {
            raw.trim().startsWith("<") -> raw

            article.type == 1 -> raw.lineSequence().filter(String::isNotBlank).joinToString("") {
                """<img src="${escape(ContentSourceParser.absolute(article.url, it))}" style="max-width:100%">"""
            }

            article.type == 2 ->
                """<video controls playsinline src="""" +
                    escape(ContentSourceParser.absolute(article.url, raw)) + """" style="width:100%"></video>"""

            else -> "<pre style=\"white-space:pre-wrap;font-family:inherit\">${escape(raw)}</pre>"
        }
    }
    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
}
