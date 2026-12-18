package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKind
import io.shenread.core.model.source.ExploreKinds
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import io.shenread.engine.url.UrlResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Source-scoped discovery state. Script failures never become successful cache entries. */
internal class ExploreSourceRules(
    private val host: HostServices,
    private val sessions: SourceSessionRepository?,
    private val limiter: SourceRateLimiter,
    private val dispatcher: CoroutineDispatcher,
) {
    private class State(val info: ExploreInfoMap, @Volatile var variable: String?) {
        var key = ""
        var raw: String? = null
    }

    private val states = object : LinkedHashMap<String, State>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, State>?): Boolean = size > MAX_SOURCES
    }
    private val locks = ConcurrentHashMap<String, Mutex>()

    suspend fun kinds(source: BookSource, refresh: Boolean): ExploreKinds = withContext(dispatcher) {
        withTimeout(TIMEOUT_MS) {
            locks.getOrPut(source.url) { Mutex() }.withLock { load(source, refresh) }
        }
    }

    suspend fun action(
        source: BookSource,
        kind: ExploreKind,
        value: String?,
        values: Map<String, String>,
    ): ExploreKinds = withContext(dispatcher) {
        withTimeout(TIMEOUT_MS) {
            locks.getOrPut(source.url) { Mutex() }.withLock {
                val state = state(source)
                state.info.putAll(values)
                if (value != null) state.info[kind.title] = value
                var refresh = false
                val runtime = runtime(source, strict = true) { refresh = true }
                kind.action?.takeIf { it.isNotBlank() }?.let { runtime.evalJsOrThrow(it, null) }
                currentCoroutineContext().ensureActive()
                state.info.saveNow()
                load(source, refresh)
            }
        }
    }

    suspend fun filters(source: BookSource, url: String): ExploreKinds = withContext(dispatcher) {
        locks.getOrPut(source.url) { Mutex() }.withLock {
            val raw = source.exploreScreen?.trim()?.takeIf(String::isNotBlank) ?: return@withLock ExploreKinds()
            val runtime = runtime(source, strict = true)
            val resolved = ExploreRuleCodec.script(raw)?.let { script ->
                val result = runtime.evalJsOrThrow(script, url)
                if (result is String) result else Gson().toJson(result)
            } ?: raw
            val node = JsonParser.parseString(resolved)
            val values = if (node.isJsonObject) {
                val selected = node.asJsonObject.get(url) ?: node.asJsonObject.get("filters") ?: node
                if (selected.isJsonObject) {
                    val array = com.google.gson.JsonArray()
                    selected.asJsonObject.entrySet().forEach { (name, choices) ->
                        array.add(
                            com.google.gson.JsonObject().apply {
                                addProperty("title", name)
                                addProperty("type", "select")
                                add("chars", choices)
                            },
                        )
                    }
                    array.toString()
                } else {
                    selected.toString()
                }
            } else {
                resolved
            }
            val info = state(source).info
            val kinds = ExploreRuleCodec.decode(values)
            kinds.filter { it.type in setOf("select", "toggle") }.forEach {
                if (info[it.title].isNullOrEmpty()) {
                    (it.default ?: it.chars.firstOrNull())?.let { v ->
                        info[it.title] =
                            v
                    }
                }
            }
            info.saveNow()
            ExploreKinds(kinds, info.get().toMap())
        }
    }

    suspend fun engine(source: BookSource, page: Int? = null, strict: Boolean = false): SourceEngine =
        SourceEngine(runtime(source, page, strict))

    suspend fun storeValues(source: BookSource, values: Map<String, String>) = withContext(dispatcher) {
        locks.getOrPut(source.url) { Mutex() }.withLock {
            state(source).info.apply {
                putAll(values)
                saveNow()
            }
            Unit
        }
    }

    private suspend fun load(source: BookSource, refresh: Boolean): ExploreKinds {
        val raw = source.exploreUrl?.trim().orEmpty()
        if (raw.isBlank()) return ExploreKinds()
        val state = state(source)
        val key = fingerprint(source)
        if (refresh) {
            state.raw = null
            sessions?.saveExploreCache(key, null)
        }
        if (state.key != key) {
            state.raw = sessions?.exploreCache(key)
            state.key = key
        }
        val runtime = runtime(source, strict = true)
        val script = ExploreRuleCodec.script(raw)
        val resolved = state.raw ?: if (script == null) {
            raw
        } else {
            when (val result = runtime.evalJsOrThrow(script, null)) {
                is String -> result
                null -> error("发现分类脚本没有返回结果")
                else -> Gson().toJson(result)
            }
        }
        val kinds = ExploreRuleCodec.decode(resolved)
        currentCoroutineContext().ensureActive()
        // Parse before caching: a malformed response must remain retryable.
        if (script != null && state.raw == null) sessions?.saveExploreCache(key, resolved)
        state.raw = resolved
        val displayed = kinds.map { kind ->
            if (kind.type in setOf("toggle", "select") && state.info[kind.title].isNullOrEmpty()) {
                (kind.default ?: kind.chars.firstOrNull())?.let { state.info[kind.title] = it }
            }
            val label = kind.viewName?.let { runtime.evalJsOrThrow(it, null)?.toString() } ?: kind.title
            kind.copy(displayTitle = label)
        }
        state.info.saveNow()
        return ExploreKinds(displayed, state.info.get().toMap())
    }

    private fun state(source: BookSource): State = synchronized(states) {
        states.getOrPut(source.url) {
            State(
                ExploreInfoMap(source.url, sessions?.exploreValues(source.url).orEmpty()) { values ->
                    sessions?.saveExploreValues(source.url, values)
                },
                sessions?.variables(source.url)?.get("source") ?: source.variable,
            )
        }
    }

    @Suppress("LateinitUsage") // The bridge calls back into its owning runtime after construction.
    private suspend fun runtime(
        source: BookSource,
        page: Int? = null,
        strict: Boolean = false,
        onRefresh: (Boolean) -> Unit = {},
    ): JsRuntime {
        val state = state(source)
        lateinit var runtime: JsRuntime
        val tag = source.url.takeIf { source.enabledCookieJar }
        val scopedHost = object : HostServices by host {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                limiter.acquire(source.url, source.concurrentRate)
                val resolved = UrlResolver(SourceEngine(runtime), source.url, tag).resolve(spec.url, page)
                val bridge = SourceScriptSupport.source(source, sessions)
                val headers = SourceScriptSupport.headers(source.header) { runtime.evalJsOrThrow(it, null) } +
                    SourceScriptSupport.headers(bridge.getLoginHeader()) { runtime.evalJsOrThrow(it, null) }
                return host.fetch(
                    resolved.copy(
                        method = if (spec.method == HttpMethod.GET) resolved.method else spec.method,
                        body = spec.body ?: resolved.body,
                        headers = headers + resolved.headers + spec.headers,
                        timeoutMs = (spec.timeoutMs ?: resolved.timeoutMs ?: TIMEOUT_MS).coerceAtMost(TIMEOUT_MS),
                        cookieTag = tag,
                    ),
                )
            }
        }
        runtime = JsRuntime(scopedHost, strict, currentCoroutineContext())
        sessions?.variables(source.url)?.forEach(runtime::putVariable)
        runtime.bind(
            source = if (sessions !=
                null
            ) {
                SourceScriptSupport.source(source, sessions)
            } else {
                ExploreSource(source, { state.variable }, writeVariable = { value ->
                    state.variable = value
                    sessions?.let { store ->
                        store.putVariable(source.url, "source", value)
                    }
                })
            },
            baseUrl = source.url,
            cookieTag = tag,
        )
        runtime.bindExplore(state.info, onRefresh)
        page?.let(runtime::setPage)
        SourceScriptSupport.library(source, host, runtime)
        return runtime
    }

    private fun fingerprint(source: BookSource): String = MessageDigest.getInstance("SHA-256")
        .digest(
            listOf(
                source.url,
                source.exploreUrl,
                source.jsLib,
                source.header,
                SourceScriptState.revision(source.url).toString(),
            ).joinToString("\u0000").toByteArray(),
        )
        .joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_SOURCES = 32
        const val TIMEOUT_MS = 30_000L
    }
}

/** Java methods are part of the discovery script API, including get()/set()/save(). */
class ExploreInfoMap(
    val sourceUrl: String,
    initial: Map<String, String>,
    private val persist: (Map<String, String>) -> Unit,
) : MutableMap<String, String> by ConcurrentHashMap(initial) {
    fun get(): MutableMap<String, String> = this
    fun set(value: Map<String, String>) {
        clear()
        putAll(value)
    }

    @JvmOverloads
    @Suppress("UnusedParameter")
    fun save(time: Int = 0, need: Boolean = true) {
        if (need) saveNow()
    }
    fun saveNow() {
        persist(toMap())
    }
}

/** Persisted source variables remain local, separate from imported source rules. */
class ExploreSource(
    private val value: BookSource,
    private val readVariable: () -> String?,
    private val writeVariable: (String) -> Unit,
    private val readData: (String) -> String = { "" },
    private val writeData: (String, String) -> Unit = { _, _ -> },
    cookieWriter: ((String?) -> Unit)? = null,
) : SourceScriptApi(value, readVariable, writeVariable, readData, writeData, cookieWriter) {
    val bookSourceUrl: String get() = value.url
    val bookSourceName: String get() = value.name
    val sourceUrl: String get() = value.url
    val sourceName: String get() = value.name
    val bookSourceType: Int get() = value.type
    val url: String get() = value.url
    val name: String get() = value.name
    val type: Int get() = value.type
    val header: String? get() = value.header
    val searchUrl: String? get() = value.searchUrl
    val exploreUrl: String? get() = value.exploreUrl
    val loginUrl: String? get() = value.loginUrl
    val loginUi: String? get() = value.loginUi
    val jsLib: String? get() = value.jsLib
    val loginCheckJs: String? get() = value.loginCheckJs
    val concurrentRate: String? get() = value.concurrentRate
    val bookUrlPattern: String? get() = value.bookUrlPattern
    val enabled: Boolean get() = value.enabled
    val enabledExplore: Boolean get() = value.enabledExplore
    val enabledCookieJar: Boolean get() = value.enabledCookieJar
    val coverDecodeJs: String? get() = value.coverDecodeJs
    val rawJson: String? get() = value.rawJson
    val eventListener: Boolean get() = value.eventListener
    val customButton: Boolean get() = value.customButton
    val exploreScreen: String? get() = value.exploreScreen
    val ruleSearch: BookSource.SearchRule? get() = value.ruleSearch
    val ruleExplore: BookSource.ExploreRule? get() = value.ruleExplore
    val ruleBookInfo: BookSource.BookInfoRule? get() = value.ruleBookInfo
    val ruleToc: BookSource.TocRule? get() = value.ruleToc
    val ruleContent: BookSource.ContentRule? get() = value.ruleContent
    val ruleReview: BookSource.ReviewRule? get() = value.ruleReview
    val bookSourceGroup: String? get() = value.group
    val customOrder: Int get() = value.customOrder
    val lastUpdateTime: Long get() = value.lastUpdateTime
    val respondTime: Long get() = value.respondTime
    val weight: Int get() = value.weight
    val bookSourceComment: String? get() = extra("bookSourceComment")
    val variableComment: String? get() = extra("variableComment")

    private fun extra(key: String): String? = value.rawJson?.let {
        runCatching {
            JsonParser.parseString(it).asJsonObject.get(key)?.takeUnless { item -> item.isJsonNull }?.asString
        }.getOrNull()
    }
}
