package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.js.RuntimeSource

/** BaseSource methods execute in the source's real rule context rather than an unrelated JS instance. */
@Suppress("TooManyFunctions") // Public BaseSource method names and overloads form one compatibility facade.
open class SourceScriptApi(
    private val definition: BookSource,
    private val readVariable: () -> String?,
    private val writeVariable: (String) -> Unit,
    private val readData: (String) -> String,
    private val writeData: (String, String) -> Unit,
    private val cookieWriter: ((String?) -> Unit)? = null,
) : RuntimeSource {
    private var runtime: JsRuntime? = null
    private var temporary: String? = null
    override fun attachRuntime(runtime: JsRuntime) {
        this.runtime = runtime
    }
    override fun javaDelegate(): Any = checkNotNull(runtime).javaFacade()
    fun getKey(): String = definition.url
    fun getTag(): String = definition.name
    fun getSource(): SourceScriptApi = this
    fun get(key: String): String = readData(key).ifBlank { readVariableMap()[key].orEmpty() }

    @JvmOverloads
    fun get(url: String, headers: Map<String, String>, timeout: Int? = null): Any? =
        checkNotNull(runtime).evalWithBindings(
            "java.get(requestUrl,requestHeaders,requestTimeout)",
            mapOf("requestUrl" to url, "requestHeaders" to headers, "requestTimeout" to timeout),
        )
    fun put(key: String, data: String): String {
        writeData(key, data)
        val variables = readVariableMap().toMutableMap()
        variables[key] = data
        writeVariable(Gson().toJson(variables))
        return data
    }
    fun getVariable(): String = readVariable().orEmpty()
    fun setVariable(variable: String?) {
        writeVariable(variable.orEmpty())
    }
    fun putVariable(variable: String?) = setVariable(variable)
    fun getTemporaryVariable(): String? = temporary
    fun setTemporaryVariable(variable: String?) {
        temporary = variable
    }
    fun getLoginHeader(): String = readData("loginHeader")
    fun getLoginHeaderMap(): Map<String, String>? = getLoginHeader().takeIf(String::isNotBlank)
        ?.let { runCatching { stringMap(it) }.getOrNull() }
    fun putLoginHeader(header: String) {
        runCatching { stringMap(header) }.getOrNull()?.entries?.firstOrNull { it.key.equals("Cookie", true) }
            ?.value?.let { replaceCookie(it) }
        writeData("loginHeader", header)
    }
    fun removeLoginHeader() {
        writeData("loginHeader", "")
        replaceCookie(null)
    }
    private fun replaceCookie(value: String?) {
        if (cookieWriter != null) cookieWriter.invoke(value) else runtime?.replaceSourceCookie(getKey(), value)
    }
    fun getLoginInfo(): String = readData("loginInfo")
    fun putLoginInfo(info: String): Boolean {
        writeData("loginInfo", info)
        return true
    }
    fun removeLoginInfo() {
        writeData("loginInfo", "")
    }

    private fun readVariableMap(): Map<String, String> = runCatching {
        val raw = readVariable().orEmpty().takeIf(String::isNotBlank) ?: return@runCatching emptyMap()
        JsonParser.parseString(raw).asJsonObject.entrySet().associate { (key, value) -> key to value.asString }
    }.getOrDefault(emptyMap())

    @JvmOverloads
    fun evalJS(script: String, bindings: Any? = null): Any? {
        val active = checkNotNull(runtime) { "Source is not attached to a script runtime" }
        val values = when (bindings) {
            is org.htmlunit.corejs.javascript.Function -> active.configuredBindings(bindings)
            is Map<*, *> -> bindings.entries.associate { it.key.toString() to it.value }
            null -> emptyMap()
            else -> error("evalJS bindings must be a function or map")
        }
        return active.evalWithBindings(
            script,
            mapOf(
                "java" to this,
                "source" to this,
                "book" to null,
                "chapter" to null,
                "baseUrl" to definition.url,
            ) + values,
        )
    }

    fun getLoginJs(): String? = definition.loginUrl?.let(SourceScriptSupport::script)

    fun login() {
        val script = getLoginJs()?.takeIf(String::isNotBlank) ?: return
        evalJS(
            "$script\nif(typeof login === 'function'){login.apply(this);}else{throw new Error('Function login not implements!!!');}",
        )
    }

    @JvmOverloads
    fun getHeaderMap(hasLoginHeader: Boolean = false): Map<String, String> =
        getHeaderMap(runtime?.defaultUserAgent() ?: io.shenread.engine.js.HostServices.DEFAULT_UA, hasLoginHeader)

    @JvmOverloads
    fun getHeaderMap(userAgent: String, hasLoginHeader: Boolean = false): Map<String, String> {
        val values = SourceScriptSupport.headers(definition.header) { evalJS(it) }.toMutableMap()
        if (values.keys.none { it.equals("User-Agent", true) }) {
            values["User-Agent"] = userAgent
        }
        if (hasLoginHeader) {
            getLoginHeaderMap()?.forEach { (key, value) ->
                values.keys.filter { it.equals(key, true) }.toList().forEach(values::remove)
                values[key] = value
            }
        }
        return values
    }

    fun getLoginInfoMap(): MutableMap<String, String> {
        if (getLoginInfo().isNotBlank()) {
            return runCatching {
                stringMap(getLoginInfo()).toMutableMap()
            }.getOrDefault(mutableMapOf())
        }
        val ui = definition.loginUi?.takeIf(String::isNotBlank) ?: return mutableMapOf()
        val raw = if (ui.startsWith("@js:", true) || ui.startsWith("<js>", true)) {
            evalJS(
                getLoginJs().orEmpty() + "\n" + SourceScriptSupport.script(ui),
                mapOf("result" to mutableMapOf<String, String>()),
            )
                .let { if (it is String) it else Gson().toJson(it) }
        } else {
            ui
        }
        val parsed = JsonParser.parseString(raw)
        val rows = when {
            parsed.isJsonArray -> parsed.asJsonArray
            parsed.isJsonObject -> parsed.asJsonObject.get("rows")?.takeIf { it.isJsonArray }?.asJsonArray
            else -> null
        } ?: return mutableMapOf()
        val values = rows.mapNotNull { item ->
            val row = item.asJsonObject
            val name = row.get("name")?.asString
            if (name == null || row.get("type")?.asString?.equals("button", true) == true) {
                null
            } else {
                val choices = row.get("chars")?.takeIf { it.isJsonArray }?.asJsonArray
                    ?: row.get("options")?.takeIf { it.isJsonArray }?.asJsonArray
                name to (
                    row.get("default")?.takeUnless { it.isJsonNull }?.asString
                        ?: row.get("defaultValue")?.takeUnless { it.isJsonNull }?.asString
                        ?: row.get("value")?.takeUnless { it.isJsonNull }?.asString
                        ?: choices?.firstOrNull()?.asString
                        ?: ""
                    )
            }
        }.toMap().toMutableMap()
        if (values.isNotEmpty()) putLoginInfo(Gson().toJson(values))
        return values
    }

    fun refreshExplore() {
        SourceScriptState.invalidate(getKey())
        runtime?.refreshExplore()
    }
    fun refreshJSLib() {
        SourceScriptSupport.invalidateLibrary(getKey())
    }
    fun putConcurrent(value: String) {
        SourceScriptState.updateRate(getKey(), value)
    }

    private fun stringMap(raw: String): Map<String, String> =
        JsonParser.parseString(raw).asJsonObject.entrySet().associate { it.key to it.value.asString }
}
