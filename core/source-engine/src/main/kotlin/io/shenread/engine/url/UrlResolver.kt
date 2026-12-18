package io.shenread.engine.url

import io.shenread.engine.SourceEngine
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.htmlunit.corejs.javascript.Context

/**
 * 把书源的 URL 规则解析成一次可执行的请求。
 *
 * 处理顺序严格对齐旧实现 `AnalyzeUrl.replaceKeyPageJs()` + `analyzeUrl()`：
 *
 * 1. `{{…}}` 内嵌表达式替换（花括号平衡、跳过字符串字面量）
 * 2. 分页占位 `<1,2,3>` 替换
 * 3. `@js:` / `<js></js>` 段替换，段间用 `@result` 引用已拼接结果
 * 4. 按 `,{` 切出 URL 与 JSON 选项
 * 5. URL 相对 baseUrl 绝对化
 * 6. 应用选项；`options.js` 的结果覆盖 URL
 * 7. 按 charset 编码 query（GET）或 form（POST）
 *
 * 分页仅替换 JS 片段之外的文本，避免把脚本标签与 `<`、`>` 比较符当成分页占位。
 */
class UrlResolver(
    private val engine: SourceEngine,
    private val baseUrl: String? = null,
    /** 当前书源标识，用于隔离 Cookie。 */
    private val cookieTag: String? = null,
) {

    fun resolve(ruleUrl: String, page: Int? = null): RequestSpec {
        if (page != null) engine.setPage(page)
        var working = interpolateBraces(ruleUrl)
        if (page != null) working = applyPagesOutsideScripts(working, page)
        working = applyJsSegments(working)

        val rule = UrlRuleParser.parse(working)
        var url = absolutize(rule.url)
        val options = rule.options

        // options.js：解析完参数后执行的 JS，结果覆盖 url
        options.js?.let { js ->
            engine.setContent(url)
            val evaluated = jsString(engine.evaluateJs(js, url))
            if (!evaluated.isNullOrBlank()) url = evaluated
        }

        val method = when {
            options.isPost -> HttpMethod.POST
            options.isHead -> HttpMethod.HEAD
            else -> HttpMethod.GET
        }

        val charset = options.charset
        val encodedUrl: String
        val body: String?
        if (method == HttpMethod.POST) {
            encodedUrl = url
            body = options.body?.let { raw ->
                if (looksStructured(raw, options.headers)) raw else UrlEncoding.encodeParams(raw, charset)
            }
        } else {
            encodedUrl = encodeQuery(url, charset)
            body = null
        }

        return RequestSpec(
            url = encodedUrl,
            method = method,
            headers = options.headers,
            body = body,
            charset = charset,
            timeoutMs = options.timeoutMs,
            followRedirects = options.followRedirects,
            retry = options.retry,
            dnsIp = options.dnsIp,
            cookieTag = cookieTag,
            useWebView = options.useWebView,
            responseAsHex = options.type != null,
        )
    }

    private fun applyPagesOutsideScripts(rule: String, page: Int): String {
        val output = StringBuilder()
        var cursor = 0
        for (script in JS_SEGMENT.findAll(rule)) {
            output.append(UrlRuleParser.applyPage(rule.substring(cursor, script.range.first), page))
            output.append(script.value)
            cursor = script.range.last + 1
        }
        output.append(UrlRuleParser.applyPage(rule.substring(cursor), page))
        return output.toString()
    }

    /** `{{…}}` 内嵌表达式 → 求值结果。 */
    private fun interpolateBraces(input: String): String {
        if (!input.contains("{{")) return input
        val out = StringBuilder()
        var cursor = 0
        while (cursor < input.length) {
            val start = input.indexOf("{{", cursor)
            val end = if (start < 0) -1 else findBalancedEnd(input, start)
            if (end < 0) {
                // 没有可替换的片段：剩余部分原样保留（括号不平衡时也不能吞内容）
                out.append(input, cursor, input.length)
                cursor = input.length
            } else {
                out.append(input, cursor, start)
                val expr = input.substring(start + 2, end)
                out.append(jsString(engine.evaluateJs(expr, null)))
                cursor = end + 2
            }
        }
        return out.toString()
    }

    /** 找与 `{{` 平衡的 `}}`；跳过引号内的括号。 */
    private fun findBalancedEnd(text: String, start: Int): Int {
        var depth = 0
        var quote: Char? = null
        var i = start
        while (i < text.length - 1) {
            val c = text[i]
            if (quote != null) {
                if (c == '\\') {
                    i++
                } else if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            when {
                c == '\'' || c == '"' -> quote = c

                text.startsWith("{{", i) -> {
                    depth++
                    i++
                }

                text.startsWith("}}", i) -> {
                    depth--
                    if (depth == 0) return i
                    i++
                }
            }
            i++
        }
        return -1
    }

    /**
     * `@js:` / `<js></js>` 段替换。
     *
     * 段与段之间的纯文本用 `@result` 引用已拼接的结果 ——
     * 这是书源里「先拼 URL 再让 JS 改一部分」的惯用写法。
     */
    private fun applyJsSegments(input: String): String {
        val matcher = JS_SEGMENT.findAll(input)
        if (!matcher.any()) return input

        var result = input
        var last = 0
        for (match in JS_SEGMENT.findAll(input)) {
            val between = input.substring(last, match.range.first).trim()
            if (between.isNotEmpty()) result = between.replace(RESULT_PLACEHOLDER, result)
            val script = match.groupValues[2].ifEmpty { match.groupValues[1] }
            engine.setContent(result)
            result = jsString(engine.evaluateJs(script, result))
            last = match.range.last + 1
        }
        val tail = input.substring(last).trim()
        if (tail.isNotEmpty()) result = tail.replace(RESULT_PLACEHOLDER, result)
        return result
    }

    private fun absolutize(url: String): String {
        if (baseUrl.isNullOrBlank()) return url
        if (url.startsWith("http://", true) || url.startsWith("https://", true)) return url
        val base = baseUrl.toHttpUrlOrNull() ?: return url
        return base.resolve(url)?.toString() ?: url
    }

    /** JS 的整数结果需要生成 /2，不能用 JVM Double.toString() 生成 /2.0。 */
    private fun jsString(value: Any?): String =
        if (value is Number) Context.toString(value) else value?.toString().orEmpty()

    private fun encodeQuery(url: String, charset: String?): String {
        val queryStart = url.indexOf('?')
        if (queryStart < 0 || queryStart == url.length - 1) return url
        val query = url.substring(queryStart + 1)
        if (UrlEncoding.looksEncoded(query)) return url
        return url.substring(0, queryStart + 1) + UrlEncoding.encodeParams(query, charset)
    }

    /** JSON / XML 体不做 form 编码，直接原样发送。 */
    private fun looksStructured(body: String, headers: Map<String, String>): Boolean {
        if (headers.keys.any { it.equals("Content-Type", true) }) return true
        val trimmed = body.trimStart()
        return trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("<")
    }

    private companion object {
        /** `<js>…</js>` 或 `@js:…`，与旧实现的 `JS_PATTERN` 一致。 */
        val JS_SEGMENT = Regex(
            """<js>([\w\W]*?)</js>|@js:([\w\W]*)""",
            RegexOption.IGNORE_CASE,
        )

        const val RESULT_PLACEHOLDER = "@result"
    }
}
