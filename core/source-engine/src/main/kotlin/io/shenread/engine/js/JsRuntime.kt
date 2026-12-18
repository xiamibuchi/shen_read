package io.shenread.engine.js

import com.script.ScriptBindings
import com.script.rhino.RhinoScriptEngine
import io.shenread.engine.RuleContext
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Rhino 运行时：把 [JsBridge] 的 `java.*` 与书源约定的作用域绑定量接到引擎。
 *
 * 绑定名必须与旧实现完全一致 —— 书源脚本直接按名字访问：
 *
 * ```
 * java / source / book / chapter / chapters / result / baseUrl
 * title / src / nextChapterUrl / rssArticle / fromBookInfo
 * ```
 *
 * 漏掉任何一个，对应书源就会抛 `ReferenceError` 或取值变成 undefined。
 */
class JsRuntime(
    private val host: HostServices = HostServices.Empty,
    private val strict: Boolean = false,
    private val coroutineContext: kotlin.coroutines.CoroutineContext = EmptyCoroutineContext,
) : RuleContext {

    private val variables = HashMap<String, String>()
    private val bridge = JsBridge(host, variables, coroutineContext)
    private var currentRuleValue: Any? = null
    private var cacheKey: String? = null
    private val cache = JsSourceCache(host, { cacheKey }, shared = true)

    fun javaFacade(): Any = javaBinding ?: bridge
    fun scriptCache(): JsSourceCache = cache
    fun defaultUserAgent(): String = host.webViewUserAgent()
    fun configuredBindings(configure: org.htmlunit.corejs.javascript.Function): Map<String, Any?> {
        RhinoScriptEngine.initialize()
        val context = org.htmlunit.corejs.javascript.Context.enter()
        return try {
            val values = linkedMapOf<String, Any?>()
            val target = org.htmlunit.corejs.javascript.Context.toObject(values, persistentScope)
            configure.call(context, persistentScope, target, arrayOf(target))
            values
        } finally {
            org.htmlunit.corejs.javascript.Context.exit()
        }
    }
    fun replaceSourceCookie(key: String, value: String?) {
        host.removeCookie(key, key)
        value?.let { host.setCookie(key, key, it) }
    }
    init {
        bridge.resolveRequest = { url ->
            io.shenread.engine.url.UrlResolver(
                io.shenread.engine.SourceEngine(this),
                bridge.baseUrl,
                bridge.cookieTag,
            ).resolve(url)
        }
        bridge.readRule = { rule -> withCurrentRule { it.getString(rule) } }
        bridge.readRules = { rule -> withCurrentRule { it.getStringList(rule) } }
    }
    private var javaBinding: Any? = null
    fun bindJava(value: Any) {
        javaBinding = value
    }
    private var imageSrc: String? = null
    private var page: Int? = null
    private var searchKey: String? = null
    private var requestUrl: String? = null
    private var event: String? = null
    fun bindEvent(value: String) {
        event = value
    }
    private var exploreInfoMap: Any? = null

    fun bindExplore(infoMap: Any, onRefresh: (Boolean) -> Unit = {}) {
        exploreInfoMap = infoMap
        bridge.onExploreRefresh = onRefresh
    }

    fun bindLoginUiCallbacks(onLoginData: (Map<String, String>) -> Unit = {}, onRefresh: (Boolean) -> Unit = {}) {
        bridge.onLoginData = onLoginData
        bridge.onExploreRefresh = onRefresh
    }

    override fun setPage(page: Int) {
        this.page = page
    }

    override fun setSearchKey(key: String) {
        searchKey = key
    }

    override fun setRequest(spec: io.shenread.engine.url.RequestSpec) {
        requestUrl = spec.url + "," + com.google.gson.Gson().toJson(
            mapOf(
                "method" to spec.method.name,
                "headers" to spec.headers,
                "body" to spec.body,
                "charset" to spec.charset,
                "retry" to spec.retry,
                "followRedirects" to spec.followRedirects,
                "dnsIp" to spec.dnsIp,
                "timeout" to spec.timeoutMs,
                "webView" to spec.useWebView,
                "type" to if (spec.responseAsHex) "binary" else null,
            ),
        )
    }

    override fun setBaseUrl(url: String) {
        bridge.baseUrl = url
    }

    override fun setChapter(chapter: Any?, title: String?) {
        bridge.chapter = chapter
        bridge.title = title
    }

    /** Image scripts use the URL as src and bytes/stream as result. Other rules retain their bindings. */
    fun bindImageUrl(url: String) {
        imageSrc = url
    }
    private val compiledCache = object : LinkedHashMap<String, com.script.CompiledScript>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, com.script.CompiledScript>?): Boolean =
            size > CACHE_LIMIT
    }

    /** 供宿主注入书源/书籍对象，脚本里通过 `java.source` 等访问。 */
    fun bind(
        source: Any? = null,
        book: Any? = null,
        chapter: Any? = null,
        chapters: Any? = null,
        baseUrl: String? = null,
        title: String? = null,
        rssArticle: Any? = null,
        nextChapterUrl: String? = null,
        fromBookInfo: Boolean = false,
        cookieTag: String? = null,
    ) {
        bridge.source = source
        cacheKey = cookieTag ?: baseUrl
        bridge.book = book
        bridge.chapter = chapter
        bridge.chapters = chapters
        bridge.baseUrl = baseUrl
        bridge.title = title
        bridge.rssArticle = rssArticle
        bridge.nextChapterUrl = nextChapterUrl
        bridge.cookieTag = cookieTag
        bridge.fromBookInfo = fromBookInfo
        (source as? RuntimeSource)?.let {
            it.attachRuntime(this)
            com.script.rhino.RhinoWrapFactory.register(source.javaClass) { scope, value, type ->
                RuntimeSourceObject(scope, value, type)
            }
        }
    }

    fun refreshExplore() {
        bridge.refreshExplore()
    }

    /** Nested source.evalJS calls keep the caller's bindings, including on script failure. */
    fun evalWithBindings(script: String, bindings: Map<String, Any?> = emptyMap()): Any? {
        RhinoScriptEngine.initialize()
        org.htmlunit.corejs.javascript.Context.enter()
        return try {
            evaluateWithBindings(script, bindings)
        } finally {
            org.htmlunit.corejs.javascript.Context.exit()
        }
    }

    private fun evaluateWithBindings(script: String, bindings: Map<String, Any?>): Any? {
        val names = bindings.keys + listOf("java", "source", "result", "src", "book", "chapter")
        val saved = names.associateWith { persistentScope.get(it, persistentScope) }
        val previous = currentRuleValue
        return try {
            val scope = bindScope(null)
            bindings.forEach { (name, value) -> scope[name] = value }
            val compiled = compiledCache.getOrPut(script) { RhinoScriptEngine.compile(script) }
            unwrap(compiled.eval(scope, coroutineContext))
        } finally {
            currentRuleValue = previous
            saved.forEach { (name, value) ->
                if (value === org.htmlunit.corejs.javascript.Scriptable.NOT_FOUND) {
                    persistentScope.delete(name)
                } else {
                    persistentScope[name] = value
                }
            }
        }
    }

    override fun putVariable(key: String, value: String) {
        variables[key] = value
    }

    override fun getVariable(key: String): String = variables[key].orEmpty()

    override fun snapshotVariables(): Map<String, String> = variables.toMap()

    override fun restoreVariables(values: Map<String, String>) {
        variables.clear()
        variables.putAll(values)
    }

    /**
     * 规则求值时复用的全局作用域。
     *
     * 为什么必须持久：书源的 `jsLib` 通过 `evalJs` 注入一次，
     * 之后每条规则的 JS 都要能调用其中定义的函数。
     * 每次新建作用域会让 jsLib 的定义立即丢失 ——
     * 表现为「函数 is not defined」然后静默返回空，且不报错。
     *
     * 与旧实现一致：同一个引擎实例内共享一份全局作用域。
     * 引擎实例是按「一次书源操作」创建的，不会跨书源串味。
     */
    private val persistentScope: ScriptBindings by lazy {
        ScriptBindings().apply { chainTo(RhinoScriptEngine.newStandardTopLevel()) }
    }

    override fun evalJs(script: String, result: Any?): Any? = if (strict) {
        evalJsOrThrow(script, result)
    } else {
        runCatching { evalJsOrThrow(script, result) }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            null
        }
    }

    /** Image loaders need the script error so that Coil exposes an error/retry state. */
    fun evalJsOrThrow(script: String, result: Any?): Any? {
        if (script.isBlank()) return null
        val scope = bindScope(result)
        val compiled = compiledCache.getOrPut(script) { RhinoScriptEngine.compile(script) }
        return unwrap(compiled.eval(scope, coroutineContext))
    }

    /**
     * 刷新持久作用域上的绑定，但**不清空已定义的函数**。
     *
     * `result` / `src` 每次求值都要更新；`java` / `source` 等在
     * [bind] 之后可能变化，也一并重设。
     */
    private fun bindScope(result: Any?): ScriptBindings = persistentScope.apply {
        currentRuleValue = result
        this["java"] = javaBinding ?: bridge
        this["cookie"] = bridge.cookieApi
        this["cache"] = cache
        this["source"] = bridge.source
        this["book"] = bridge.book
        this["chapter"] = bridge.chapter
        this["chapters"] = bridge.chapters
        this["baseUrl"] = bridge.baseUrl
        this["title"] = bridge.title
        this["nextChapterUrl"] = bridge.nextChapterUrl
        this["rssArticle"] = bridge.rssArticle
        this["fromBookInfo"] = bridge.fromBookInfo
        this["event"] = event
        requestUrl?.let { this["url"] = it }
        this["result"] = result
        this["src"] = imageSrc ?: result
        exploreInfoMap?.let { this["infoMap"] = it }
        this["page"] = page
        this["searchPage"] = page
        this["key"] = searchKey
        this["searchKey"] = searchKey
    }

    private fun <T> withCurrentRule(read: (io.shenread.engine.SourceEngine) -> T): T {
        val value = currentRuleValue
        val resultBinding = persistentScope.get("result", persistentScope)
        val srcBinding = persistentScope.get("src", persistentScope)
        return try {
            read(io.shenread.engine.SourceEngine(this).setContent(value, bridge.baseUrl))
        } finally {
            currentRuleValue = value
            persistentScope["result"] = resultBinding
            persistentScope["src"] = srcBinding
        }
    }

    /** 转发给宿主：引擎自己不认识 WebView。 */
    override fun webView(html: String?, url: String?, js: String?, cacheFirst: Boolean): String? =
        host.webViewForSource(html, url, js, cacheFirst, bridge.cookieTag)

    override fun httpGet(url: String): String? = runCatching {
        runBlocking(coroutineContext.minusKey(kotlin.coroutines.ContinuationInterceptor)) {
            host.fetch(io.shenread.engine.url.RequestSpec(url = url, cookieTag = bridge.cookieTag))
        }.body
    }.getOrNull()

    /**
     * Rhino 的返回值可能是 `NativeArray` / `NativeObject` / `Undefined`，
     * 引擎侧按 Kotlin 类型判断（List / Map / null），必须先归一化。
     */
    private fun unwrap(value: Any?): Any? = when (value) {
        null -> null

        is org.htmlunit.corejs.javascript.Undefined -> null

        is org.htmlunit.corejs.javascript.NativeArray -> (0 until value.length.toInt())
            .map { index -> unwrap(value.get(index, value)) }

        is org.htmlunit.corejs.javascript.NativeObject ->
            value.ids
                .associate { id -> id.toString() to unwrap(value.get(id)) }

        is org.htmlunit.corejs.javascript.Wrapper -> unwrap(value.unwrap())

        else -> value
    }

    private companion object {
        const val CACHE_LIMIT = 64
    }
}
