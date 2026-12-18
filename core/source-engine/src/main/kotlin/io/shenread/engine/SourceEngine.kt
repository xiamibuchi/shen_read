package io.shenread.engine

import io.shenread.engine.grammar.RuleMode
import io.shenread.engine.grammar.RulePipeline
import io.shenread.engine.grammar.SourceRule
import io.shenread.engine.url.RequestSpec
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/**
 * 引擎与宿主之间的上下文。
 *
 * 引擎不直接认识 Book / BookChapter / 网络 / 缓存 —— 这些通过本接口注入。
 * 好处是引擎可以在纯 JVM 里测试，也不会像旧实现那样把 UI 与 Service 拖进来
 * （旧 `JsExtensions` 直接 import 了三个 Activity）。
 */
interface RuleContext {

    /** 变量表：`@put:` 写入、`@get:` 与 JS 读取。 */
    fun putVariable(key: String, value: String)

    fun getVariable(key: String): String

    /** 执行 JS 片段。S3 接入 Rhino 后由其实现。 */
    fun evalJs(script: String, result: Any?): Any?

    /** URL 规则中的分页变量，必须在模板和脚本求值前绑定。 */
    fun setPage(page: Int) = Unit
    fun setSearchKey(key: String) = Unit
    fun setRequest(spec: RequestSpec) = Unit

    fun setBaseUrl(url: String) = Unit
    fun setChapter(chapter: Any?, title: String?) = Unit
    fun snapshotVariables(): Map<String, String> = emptyMap()
    fun restoreVariables(values: Map<String, String>) = Unit

    /** `java.ajax` 等网络绑定，由宿主注入。 */
    fun httpGet(url: String): String?

    /**
     * 在真实浏览器里执行一段 JS（`@webjs` 与 `java.webView`）。
     *
     * 引擎只声明能力，实现放在数据层 —— WebView 需要 Android Context
     * 与主线程，而 source-engine 要保持能在纯 JVM 里测试。
     */
    fun webView(html: String?, url: String?, js: String?, cacheFirst: Boolean): String? = null

    object Empty : RuleContext {
        private val variables = HashMap<String, String>()

        override fun putVariable(key: String, value: String) {
            variables[key] = value
        }

        override fun getVariable(key: String): String = variables[key].orEmpty()

        override fun snapshotVariables(): Map<String, String> = variables.toMap()

        override fun restoreVariables(values: Map<String, String>) {
            variables.clear()
            variables.putAll(values)
        }

        override fun evalJs(script: String, result: Any?): Any? = null

        override fun httpGet(url: String): String? = null
    }
}

/**
 * 书源解析引擎的对外门面。
 *
 * 与旧项目 `AnalyzeRule`（1059 行）的职责对照：
 * - 保留：规则语法、四种求值模式、`&&`/`||`/`%%` 组合、变量与表达式插值、`##` 替换
 * - 剥离：书源/书籍实体依赖 → [RuleContext]
 * - 剥离：网络与缓存 → [RuleContext]
 * - 剥离：JS 运行时 → `legacy:rhino`（S3 接入）
 */
class SourceEngine(private val context: RuleContext = RuleContext.Empty) {

    private var content: Any? = null

    var baseUrl: String? = null
        private set

    fun setContent(value: Any?, baseUrl: String? = null): SourceEngine {
        content = value
        if (baseUrl != null) {
            this.baseUrl = baseUrl
            context.setBaseUrl(baseUrl)
        }
        return this
    }

    /** 直接执行一段 JS。供 URL 模板插值与 `{{…}}` 使用。 */
    fun evaluateJs(script: String, result: Any?): Any? = context.evalJs(script, result)

    fun setPage(page: Int) = context.setPage(page)
    fun setSearchKey(key: String) = context.setSearchKey(key)
    fun setRequest(spec: RequestSpec) = context.setRequest(spec)

    /** Item rules share operation variables and JS scope, while retaining their own content. */
    fun fork(value: Any?, baseUrl: String? = this.baseUrl): SourceEngine =
        SourceEngine(context).setContent(value, baseUrl)

    fun fork(): SourceEngine = fork(content, baseUrl)

    fun setChapter(chapter: Any?, title: String?) = context.setChapter(chapter, title)

    /** Child records inherit page variables, but cannot leak their own variables into another record. */
    fun <T> withVariableScope(action: () -> T): T {
        val values = context.snapshotVariables()
        return try {
            action()
        } finally {
            context.restoreVariables(values)
        }
    }

    /** 写入变量（`@put:` 之外的显式写入）。 */
    fun putVariable(key: String, value: String) = context.putVariable(key, value)

    /** 读变量。 */
    fun getVariable(key: String): String = context.getVariable(key)

    fun snapshotVariables(): Map<String, String> = context.snapshotVariables()

    private fun applyPutRules(parsed: SourceRule, value: Any) {
        parsed.putMap.forEach { (key, rule) -> context.putVariable(key, fork(value).getString(rule)) }
    }

    /** 取第一个结果；无结果返回空串（旧实现同样不返回 null）。 */
    fun getString(rule: String?): String = getStringList(rule).firstOrNull().orEmpty()

    /**
     * 取全部结果。
     *
     * 规则可能由多段组成（`$.a@js:…`、`a@href<js>…</js>`），
     * 按段顺序求值，前一段的输出作为后一段的输入。
     */
    fun getStringList(rule: String?): List<String> {
        if (rule.isNullOrBlank()) return emptyList()
        val current = content ?: return emptyList()

        val segments = if (RulePipeline.hasJsSegment(rule)) {
            RulePipeline.split(rule)
        } else {
            listOf(SourceRule(rule))
        }
        if (segments.isEmpty()) return emptyList()

        var result: Any = current
        var output: List<String> = emptyList()

        for (parsed in segments) {
            // @put 必须在求值前写入变量表
            applyPutRules(parsed, result)

            val rendered = parsed.render(
                regexGroups = null,
                variableLookup = context::getVariable,
                expressionEval = ::evaluateExpression,
            )
            // JS 片段允许空脚本（返回原值）；其他模式下空规则视为无结果
            if (rendered.rule.isEmpty() && parsed.mode != RuleMode.Js) return emptyList()

            output = if (parsed.valueTemplate) {
                listOf(rendered.rule)
            } else if (parsed.mode == RuleMode.Js) {
                toResultList(context.evalJs(rendered.rule, result))
            } else if (parsed.mode == RuleMode.WebJs) {
                webViewResult(rendered.rule, result)
            } else {
                evaluate(effectiveMode(parsed, result), rendered.rule, result)
            }

            if (rendered.replaceRegex != null) {
                output = output.map { applyReplace(it, rendered) }
            }
            // 下一段接收本段结果：单值传字符串，多值传列表
            result = if (output.size == 1) output.first() else output
        }
        return output
    }

    /** 把 JS 返回值规整成字符串列表（Rhino 可能返回 CharSequence / 数组 / null）。 */
    private fun toResultList(value: Any?): List<String> = when (value) {
        null -> emptyList()

        // Rhino 的 undefined 不是 null，toString 为 "undefined"
        is CharSequence if value.toString() == "undefined" -> emptyList()

        is CharSequence -> listOf(value.toString())

        is Iterable<*> -> value.mapNotNull { it?.let(io.shenread.engine.evaluate.JsonPathRule::asRuleContent) }

        is Array<*> -> value.mapNotNull { it?.let(io.shenread.engine.evaluate.JsonPathRule::asRuleContent) }

        else -> listOf(io.shenread.engine.evaluate.JsonPathRule.asRuleContent(value))
    }

    /**
     * 取列表：把规则命中的每一项拆成独立的「内容对象」。
     *
     * 书源列表规则（如搜索结果的 `bookList`）选中的是一组节点，
     * 后续子规则必须**逐项**作用，否则会把整页第一个匹配套用到所有项上。
     *
     * - CSS：返回 jsoup `Element` 本体（保留元素身份，子规则才能按节点取值）
     * - XPath：返回每项的 outerHTML
     * - JSONPath：返回每项的 JSON 文本
     */
    fun getElementList(rule: String?): List<Any> {
        if (rule.isNullOrBlank()) return emptyList()
        val current = content ?: return emptyList()
        val segments = if (RulePipeline.hasJsSegment(rule)) RulePipeline.split(rule) else listOf(SourceRule(rule))
        var value: Any = current
        var nodes: List<Any> = emptyList()
        for (parsed in segments) {
            applyPutRules(parsed, value)
            val rendered = parsed.render(null, context::getVariable, ::evaluateExpression)
            nodes = selectElements(parsed, rendered.rule, value)
            if (rendered.replaceRegex != null) {
                nodes = nodes.map { applyReplace(io.shenread.engine.evaluate.JsonPathRule.asRuleContent(it), rendered) }
            }
            value = nodes.singleOrNull() ?: nodes
        }
        return nodes
    }

    private fun selectElements(parsed: SourceRule, rule: String, value: Any): List<Any> =
        when (effectiveMode(parsed, value)) {
            RuleMode.Json -> io.shenread.engine.evaluate.JsonPathRule.elements(
                io.shenread.engine.evaluate.JsonPathRule.asRuleContent(value),
                rule,
            )

            RuleMode.Default -> asElement(value)?.let {
                io.shenread.engine.evaluate.CssRule.selectAll(it, rule)
            }.orEmpty()

            RuleMode.XPath -> io.shenread.engine.evaluate.XPathRule.evaluate(value, rule)

            RuleMode.Js -> when (val result = context.evalJs(rule, value)) {
                is Iterable<*> -> result.filterNotNull()
                is Array<*> -> result.filterNotNull()
                null -> emptyList()
                else -> listOf(result)
            }

            RuleMode.WebJs -> webViewResult(rule, value)

            else -> emptyList()
        }

    private fun effectiveMode(rule: SourceRule, value: Any?): RuleMode {
        if (rule.mode != RuleMode.Default || rule.explicitCss) return rule.mode
        val json = when (value) {
            is Map<*, *>, is List<*> -> true

            is String -> value.trimStart().let {
                (it.startsWith("{") || it.startsWith("[")) && runCatching {
                    io.shenread.engine.evaluate.JsonPathRule.contextOf(value)
                }.isSuccess
            }

            else -> false
        }
        return if (json) RuleMode.Json else rule.mode
    }

    /** 取原始内容对象（Element / JSON 片段等），供上层继续解析。 */
    fun getElement(rule: String?): Any? {
        if (rule.isNullOrBlank()) return content
        val current = content ?: return null
        val parsed = SourceRule(rule)
        applyPutRules(parsed, current)
        val rendered = parsed.render(null, context::getVariable, ::evaluateExpression).rule
        return when (effectiveMode(parsed, current)) {
            RuleMode.XPath ->
                io.shenread.engine.evaluate.XPathRule
                    .evaluate(current, rendered).firstOrNull()

            RuleMode.Json ->
                io.shenread.engine.evaluate.JsonPathRule
                    .evaluate(io.shenread.engine.evaluate.JsonPathRule.asRuleContent(current), rendered).firstOrNull()

            RuleMode.Regex ->
                io.shenread.engine.evaluate.RegexRule
                    .evaluate(current.toString(), rendered).firstOrNull()

            RuleMode.Js -> context.evalJs(rendered, current)

            RuleMode.WebJs -> context.webView(current.toString(), baseUrl, rendered, false)

            RuleMode.Default -> asElement(current)?.let { root ->
                io.shenread.engine.evaluate.CssRule.select(root, rendered.trim()).firstOrNull()
            }
        }
    }

    // ────────────────────────────────────────────────────────────

    private fun evaluate(mode: RuleMode, rule: String, current: Any?): List<String> = when (mode) {
        RuleMode.XPath -> io.shenread.engine.evaluate.XPathRule.evaluate(current, rule)

        RuleMode.Json -> current?.let {
            io.shenread.engine.evaluate.JsonPathRule.evaluate(
                io.shenread.engine.evaluate.JsonPathRule.asRuleContent(it),
                rule,
            )
        }.orEmpty()

        RuleMode.Regex -> io.shenread.engine.evaluate.RegexRule.evaluate(current.toString(), rule)

        RuleMode.Js ->
            listOf(context.evalJs(rule, current)?.toString().orEmpty()).filter { it.isNotEmpty() }

        // `@webjs` 必须在真实浏览器里执行：这类源的内容是页面 JS 渲染出来的，
        // 在 Rhino 里跑同一段 JS 拿到的只是「还没渲染」的骨架。
        RuleMode.WebJs -> webViewResult(rule, current)

        RuleMode.Default -> {
            val root = asElement(current)
            if (root == null) emptyList() else io.shenread.engine.evaluate.CssRule.evaluate(root, rule)
        }
    }

    private fun asElement(value: Any?): Element? = when (value) {
        is Element -> value
        is org.jsoup.nodes.Document -> value.body() ?: value
        else -> value?.toString()?.takeIf { it.isNotBlank() }?.let { Jsoup.parse(it).body() }
    }

    /**
     * 在 WebView 里执行一段 JS，取回结果。
     *
     * `html` 为空时让 WebView 自己去加载 [baseUrl]（这类源往往是「打开页面 → 等 JS 渲染 → 取内容」）。
     * 执行失败返回空列表：书源规则失败不应该让整条链路崩掉。
     */
    private fun webViewResult(script: String, current: Any?): List<String> {
        val html = when (current) {
            null -> null
            is Element -> current.outerHtml()
            is org.jsoup.nodes.Document -> current.outerHtml()
            else -> current.toString()
        }?.takeIf { it.isNotBlank() }

        val raw = context.webView(html, baseUrl, script, false) ?: return emptyList()
        return listOf(raw).filter { it.isNotEmpty() }
    }

    /** `{{…}}` 求值：内容是规则则递归求值，否则交给 JS。 */
    private fun evaluateExpression(expr: String): Any? {
        val trimmed = expr.trim()
        val isRule = trimmed.startsWith("@") ||
            trimmed.startsWith("$.") ||
            trimmed.startsWith("$[") ||
            trimmed.startsWith("//")
        return if (isRule) getString(trimmed) else context.evalJs(trimmed, content)
    }

    private fun applyReplace(text: String, rendered: SourceRule.Rendered): String {
        val regex = rendered.replaceRegex ?: return text
        return runCatching {
            val pattern = Regex(regex)
            if (rendered.replaceFirst) {
                pattern.replaceFirst(text, rendered.replacement)
            } else {
                pattern.replace(text, rendered.replacement)
            }
        }.getOrDefault(text)
    }
}
