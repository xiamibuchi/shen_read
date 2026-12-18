package io.shenread.core.data.source

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.ArticlePage
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ContentCategory
import io.shenread.core.model.source.ContentQuery
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsResponse
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import io.shenread.engine.url.UrlResolver
import kotlinx.coroutines.currentCoroutineContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject

/** RSS/Atom and Legado rule-driven article feeds share the source HTTP and JS runtime. */
class ContentSourceParser @Inject constructor(
    private val host: HostServices,
    private val sessions: SourceSessionRepository? = null,
    private val limiter: SourceRateLimiter = SourceRateLimiter(),
) {
    suspend fun articleRequest(source: ContentSource, article: SubscriptionArticle): RequestSpec {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val (engine, _) = context(source, node, article)
        val tag = source.sourceUrl.takeIf { node.flag("enabledCookieJar", true) }
        val spec = UrlResolver(engine, source.sourceUrl, tag).resolve(article.url)
        val headers = SourceScriptSupport.headers(node.text("header")) { engine.evaluateJs(it, null) } +
            loginHeaders(source) + spec.headers
        return spec.copy(headers = headers)
    }
    suspend fun resourceHeaders(source: ContentSource, url: String): Map<String, String> {
        val headers = requestHeaders(source)
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val cookie = if (node.flag("enabledCookieJar", true)) host.getCookie(source.sourceUrl, url) else ""
        return headers + if (cookie.isBlank()) emptyMap() else mapOf("Cookie" to cookie)
    }
    suspend fun requestHeaders(source: ContentSource): Map<String, String> {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val (engine, _) = context(source, node)
        return SourceScriptSupport.headers(node.text("header")) { engine.evaluateJs(it, null) } + loginHeaders(source)
    }

    private fun loginHeaders(source: ContentSource): Map<String, String> = SourceScriptSupport.headers(
        sessions?.variables(source.sourceUrl)?.get("data:loginHeader")?.takeIf(String::isNotBlank),
    ) { null }

    suspend fun categories(source: ContentSource): List<ContentCategory> {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val raw = node.text("sortUrl")?.takeIf(String::isNotBlank) ?: return emptyList()
        val (engine, _) = context(source, node)
        val value = ExploreRuleCodec.script(raw)?.let { engine.evaluateJs(it, null) } ?: raw
        val text = if (value is String) value else com.google.gson.Gson().toJson(value)
        val normalized = if (text.trim().startsWith("[")) {
            JsonParser.parseString(text).asJsonArray.apply {
                forEach { item ->
                    if (item.isJsonObject && !item.asJsonObject.has("title")) {
                        item.asJsonObject.add("title", item.asJsonObject.get("name"))
                    }
                }
            }.toString()
        } else {
            text
        }
        return ExploreRuleCodec.decode(normalized).filter {
            it.isLink
        }.map { ContentCategory(it.title, it.url.orEmpty()) }
    }

    suspend fun overrideUrl(source: ContentSource, article: SubscriptionArticle, url: String): Boolean {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val rule = node.text("shouldOverrideUrlLoading") ?: return false
        val (engine, _) = context(source, node, article)
        engine.setContent(url, article.url)
        engine.putVariable("url", url)
        val script = "var url = " + com.google.gson.Gson().toJson(url) + ";\n" + SourceScriptSupport.script(rule)
        return engine.evaluateJs(script, url)?.toString()?.lowercase() in setOf("true", "1", "yes")
    }

    suspend fun page(source: ContentSource, url: String? = null, query: ContentQuery = ContentQuery()): ArticlePage {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val (engine, fetch) = context(source, node, page = query.page)
        val type = node.number("type")
        engine.putVariable("key", query.keyword.orEmpty())
        engine.setSearchKey(query.keyword.orEmpty())
        engine.setPage(query.page)
        if (node.flag("singleUrl")) {
            val raw = node.text("sortUrl").orEmpty()
            val resolved = ExploreRuleCodec.script(raw)?.let { engine.evaluateJs(it, null)?.toString() } ?: raw
            val link = absolute(source.sourceUrl, url ?: resolved.ifBlank { source.sourceUrl })
            return ArticlePage(
                listOf(
                    SubscriptionArticle(
                        key(source.sourceUrl, link),
                        source.sourceUrl,
                        source.sourceName,
                        link,
                        type = type,
                    ),
                ),
            )
        }
        val target = listTarget(source, node, engine, url, query)
        val resolvedTarget = target.replace("{{key}}", java.net.URLEncoder.encode(query.keyword.orEmpty(), "UTF-8"))
            .replace("{{page}}", query.page.toString())
        val response = fetch(resolvedTarget)
        engine.setContent(response.body.orEmpty(), response.finalUrl)
        val listRule = node.text("ruleArticles")
        if (listRule.isNullOrBlank()) {
            val feed = ContentFeedParser.parse(source, response)
            val rule = node.text("ruleNextPage")
            return when {
                rule.equals("PAGE", true) -> feed.copy(nextUrl = target.takeIf { feed.articles.isNotEmpty() })

                !rule.isNullOrBlank() -> feed.copy(
                    nextUrl = engine.getString(rule)?.takeIf(String::isNotBlank)
                        ?.let { absolute(response.finalUrl, it) }?.takeUnless { it == response.finalUrl },
                )

                else -> feed
            }
        }
        val items = engine.getElementList(listRule.removePrefix("-")).mapNotNull { item ->
            engine.withVariableScope {
                val child = engine.fork(item, response.finalUrl)
                val title = child.getString(node.text("ruleTitle"))?.trim().orEmpty()
                val link = child.getString(node.text("ruleLink"))?.takeIf(String::isNotBlank)
                    ?.let { absolute(response.finalUrl, it) }
                if (title.isBlank() || link.isNullOrBlank()) return@withVariableScope null
                SubscriptionArticle(
                    key(source.sourceUrl, link),
                    source.sourceUrl,
                    title,
                    link,
                    description = child.getString(node.text("ruleDescription")).orEmpty(),
                    image = child.getString(node.text("ruleImage"))?.takeIf(String::isNotBlank)
                        ?.let { absolute(response.finalUrl, it) },
                    pubDate = child.getString(node.text("rulePubDate"))?.takeIf(String::isNotBlank),
                    type = type,
                )
            }
        }.distinctBy { it.id }
        val nextRule = node.text("ruleNextPage")
        if (nextRule.equals("PAGE", ignoreCase = true)) {
            return ArticlePage(
                if (listRule.startsWith("-")) items.reversed() else items,
                target.takeIf {
                    items.isNotEmpty()
                },
            )
        }
        val next = nextRule?.let { engine.getString(it) }
            ?.takeIf(String::isNotBlank)?.let {
                absolute(response.finalUrl, it)
            }?.takeUnless { it == response.finalUrl }
        return ArticlePage(if (listRule.startsWith("-")) items.reversed() else items, next)
    }

    private suspend fun listTarget(
        source: ContentSource,
        node: JsonObject,
        engine: SourceEngine,
        url: String?,
        query: ContentQuery,
    ): String {
        val template = query.keyword?.takeIf(String::isNotBlank)?.let {
            requireNotNull(node.text("searchUrl")) { "此订阅没有搜索规则" }
        } ?: query.categoryUrl
        return url ?: template ?: node.text("sortUrl")?.let { raw ->
            val resolved = ExploreRuleCodec.script(raw)?.let { engine.evaluateJs(it, null)?.toString() } ?: raw
            if (resolved.trim().startsWith("[")) {
                categories(source).firstOrNull()?.url
            } else if ("::" in resolved) {
                ExploreRuleCodec.decode(resolved).firstOrNull { it.isLink }?.url
            } else {
                resolved
            }
        } ?: source.sourceUrl
    }

    suspend fun content(source: ContentSource, article: SubscriptionArticle): String {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        val (engine, fetch) = context(source, node, article)
        node.text("startHtml")?.takeIf(String::isNotBlank)?.let {
            return ExploreRuleCodec.script(it)?.let { script -> engine.evaluateJs(script, article.url)?.toString() }
                ?: it
        }
        val rule = node.text("ruleContent")
        val parts = mutableListOf<String>()
        val visited = mutableSetOf<String>()
        var next: String? = article.url
        while (next != null) {
            check(visited.add(next) && visited.size <= MAX_CONTENT_PAGES) { "正文分页循环或超过 50 页" }
            val response = fetch(next)
            engine.setContent(response.body.orEmpty(), response.finalUrl)
            parts += if (rule.isNullOrBlank()) response.body.orEmpty() else engine.getString(rule).orEmpty()
            next = node.text("ruleNextContentUrl")?.let { engine.getString(it) }
                ?.takeIf(String::isNotBlank)?.let { absolute(response.finalUrl, it) }
        }
        return parts.joinToString("\n")
    }

    internal suspend fun context(
        source: ContentSource,
        node: JsonObject,
        article: SubscriptionArticle? = null,
        page: Int? = null,
    ): Pair<SourceEngine, suspend (String) -> HttpResult> {
        val bookSource = BookSource(
            source.sourceUrl,
            source.sourceName,
            jsLib = node.text("jsLib"),
            header = node.text("header"),
            loginCheckJs = node.text("loginCheckJs"),
            loginUrl = node.text("loginUrl"), loginUi = node.text("loginUi"),
            concurrentRate = node.text("concurrentRate"),
            enabledCookieJar = node.flag("enabledCookieJar", true),
        )
        val runtime = JsRuntime(host, true, currentCoroutineContext())
        runtime.bind(
            source = SourceScriptSupport.source(bookSource, sessions),
            rssArticle = article,
            baseUrl = source.sourceUrl,
            cookieTag = source.sourceUrl.takeIf { bookSource.enabledCookieJar },
        )
        SourceScriptSupport.library(bookSource, host, runtime)
        val engine = SourceEngine(runtime)
        val fetch: suspend (String) -> HttpResult = { target ->
            val spec = UrlResolver(engine, source.sourceUrl, source.sourceUrl.takeIf { bookSource.enabledCookieJar })
                .resolve(target, page)
            engine.setRequest(spec)
            val headers = SourceScriptSupport.headers(bookSource.header) { runtime.evalJsOrThrow(it, null) } +
                loginHeaders(source)
            limiter.acquire(source.sourceUrl, bookSource.concurrentRate)
            val response = host.fetch(spec.copy(headers = headers + spec.headers))
            if (response.statusCode == 0 && response.error != null) throw java.io.IOException(response.error)
            if (!response.isSuccessful) throw java.io.IOException("内容订阅请求失败：HTTP ${response.statusCode}")
            val checked = bookSource.loginCheckJs?.let { script ->
                runtime.evalJsOrThrow(
                    SourceScriptSupport.script(script),
                    JsResponse(
                        response.body,
                        response.statusCode,
                        response.url,
                        response.finalUrl,
                        response.headers,
                        host.getCookie(source.sourceUrl, response.finalUrl),
                        response.error,
                    ),
                )
            }
            when (checked) {
                is String -> response.copy(body = checked)
                is JsResponse -> checked.toHttpResult()
                else -> response
            }
        }
        return engine to fetch
    }

    companion object {
        private const val MAX_CONTENT_PAGES = 50
        fun key(source: String, url: String): String = MessageDigest.getInstance("SHA-256")
            .digest((source + "\u0000" + url).toByteArray()).joinToString("") { "%02x".format(it) }
        fun absolute(base: String, value: String): String {
            val options = Regex(",\\s*\\{").find(value)?.range?.first ?: value.length
            val target = value.substring(0, options).trim().replace(" ", "%20")
            val origin = address(base)
            return URI(origin).resolve(target).toString() + value.substring(options)
        }
        fun address(value: String): String = value.substring(
            0,
            Regex(",\\s*\\{").find(value)?.range?.first ?: value.length,
        )
    }
}

internal fun JsonObject.text(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
internal fun JsonObject.flag(key: String, fallback: Boolean = false): Boolean =
    get(key)?.takeIf { it.isJsonPrimitive }?.asBoolean ?: fallback
internal fun JsonObject.number(key: String): Int = get(key)?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
