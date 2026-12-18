package io.shenread.engine.url

import com.google.gson.JsonElement
import com.google.gson.JsonParser

/**
 * URL 规则里的可选参数段。
 *
 * 书源写法：`https://site.com/search,{"method":"POST","headers":{"UA":"x"},"body":"k={{key}}"}`
 *
 * 分隔符是 `,` + 紧随的 `{`（正则 `\s*,\s*(?=\{)`），因此 URL 里带逗号不会被误切 ——
 * 这个约定从旧实现继承，改动会导致一批书源解析错位。
 */
data class UrlOptions(
    val method: String? = null,
    val charset: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val retry: Int = 0,
    val type: String? = null,
    val useWebView: Boolean = false,
    val webJs: String? = null,
    /** 解析完 URL 参数后执行的 JS，结果覆盖 URL。 */
    val js: String? = null,
    /** 拿到响应后执行的 JS，结果覆盖 body。 */
    val bodyJs: String? = null,
    val timeoutMs: Long? = null,
    val followRedirects: Boolean? = null,
    val dnsIp: String? = null,
) {
    val isPost: Boolean get() = method.equals("POST", ignoreCase = true)
    val isHead: Boolean get() = method.equals("HEAD", ignoreCase = true)
}

/** 一条解析后的 URL 规则：URL 主体 + 可选参数。 */
data class UrlRule(val url: String, val options: UrlOptions)

object UrlRuleParser {

    /** `,` 后紧跟 `{` 才是参数段起始（用前瞻断言，不消耗 `{`）。 */
    private val OPTION_SEPARATOR = Regex("""\s*,\s*(?=\{)""")

    /** 分页占位：`https://a.com/list/<1,2,3>.html`。 */
    private val PAGE_PATTERN = Regex("<(.*?)>")

    fun parse(ruleUrl: String): UrlRule {
        val match = OPTION_SEPARATOR.find(ruleUrl)
        if (match == null) return UrlRule(ruleUrl.trim(), UrlOptions())

        val url = ruleUrl.substring(0, match.range.first).trim()
        val json = ruleUrl.substring(match.range.last + 1).trim()
        return UrlRule(url, parseOptions(json))
    }

    /**
     * 替换分页占位。`page` 是 1 基页码，超出候选列表时取最后一个。
     *
     * 书源里 `<1,2,3>` 表示第 1/2/3 页分别用这些值，
     * 更多页沿用最后一个 —— 漏掉这个回退会让翻页在第 4 页后全部失败。
     */
    fun applyPage(ruleUrl: String, page: Int): String = PAGE_PATTERN.replace(ruleUrl) { match ->
        val candidates = match.groupValues[1].split(",").map { it.trim() }
        if (candidates.isEmpty()) {
            match.value
        } else {
            candidates[(page - 1).coerceIn(0, candidates.lastIndex)]
        }
    }

    private fun parseOptions(json: String): UrlOptions {
        val obj = try {
            JsonParser.parseString(json).asJsonObject
        } catch (error: com.google.gson.JsonParseException) {
            throw IllegalArgumentException("URL 请求选项不是有效的 JSON 对象", error)
        } catch (error: IllegalStateException) {
            throw IllegalArgumentException("URL 请求选项不是有效的 JSON 对象", error)
        }

        fun str(name: String): String? = obj.get(name)?.takeUnless { it.isJsonNull }?.let { element ->
            runCatching { element.asString }.getOrNull()
        }?.takeIf { it.isNotBlank() }

        fun bool(name: String): Boolean? = obj.get(name)?.let { element ->
            runCatching { element.asBoolean }.getOrNull()
        }

        fun long(name: String): Long? = str(name)?.toLongOrNull()

        val headers = buildMap {
            obj.get("headers")?.takeIf { it.isJsonObject }?.asJsonObject?.entrySet()
                ?.forEach { (key, value) -> put(key, value.asPlainString()) }
        }

        val body = obj.get("body")?.takeUnless { it.isJsonNull }?.let { element ->
            // 对象/数组形式的 body 要序列化回 JSON 字符串
            if (element.isJsonPrimitive) element.asString else element.toString()
        }?.takeIf { it.isNotBlank() }

        return UrlOptions(
            method = str("method"),
            charset = str("charset"),
            headers = headers,
            body = body,
            retry = str("retry")?.toIntOrNull() ?: 0,
            type = str("type"),
            useWebView = when (val w = obj.get("webView")) {
                null -> false
                else -> !w.isJsonNull && w.toString() !in setOf("false", "\"false\"", "\"\"")
            },
            webJs = str("webJs"),
            js = str("js"),
            bodyJs = str("bodyJs"),
            timeoutMs = long("timeout"),
            followRedirects = bool("followRedirects"),
            dnsIp = str("dnsIp") ?: str("resolveIp"),
        )
    }

    private fun JsonElement.asPlainString(): String = if (isJsonPrimitive) asString else toString()
}
