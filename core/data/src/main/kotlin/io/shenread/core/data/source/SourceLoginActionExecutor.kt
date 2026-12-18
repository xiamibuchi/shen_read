package io.shenread.core.data.source

import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

data class SourceLoginActionResult(
    val value: String,
    val loginData: Map<String, String> = emptyMap(),
    val refreshed: Boolean = false,
)

/** Runs loginUi scripts in the source-scoped runtime used by ordinary source rules. */
class SourceLoginActionExecutor @Inject constructor(
    private val host: HostServices,
    private val sessions: SourceSessionRepository?,
) {
    suspend fun loginInfo(source: BookSource): Map<String, String> = withRuntime(source, emptyMap()) { _, bridge, _ ->
        bridge.getLoginInfoMap().toMap()
    }

    suspend fun loginUi(source: BookSource, values: Map<String, String>): String? {
        val raw = source.loginUi?.trim()?.takeIf(String::isNotBlank) ?: return null
        if (!raw.startsWith("@js:", true) && !raw.startsWith("<js>", true)) return raw
        return evaluate(source, SourceScriptSupport.script(raw), values)
    }

    suspend fun evaluate(source: BookSource, script: String, values: Map<String, String>): String =
        withRuntime(source, values) { runtime, _, _ ->
            runtime.evalWithBindings(
                buildScript(source, SourceScriptSupport.script(script)),
                bindings(values),
            )?.let { if (it is String) it else com.google.gson.Gson().toJson(it) }.orEmpty()
        }

    suspend fun execute(source: BookSource, action: String, values: Map<String, String>): SourceLoginActionResult =
        withContext(Dispatchers.IO) {
            withTimeout(TIMEOUT_MS) {
                val trimmed = action.trim()
                if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                    host.openSourceUrl(trimmed, null, source.url)
                    return@withTimeout SourceLoginActionResult("")
                }
                var updated = emptyMap<String, String>()
                var refreshed = false
                val value = withRuntime(source, values) { runtime, _, _ ->
                    runtime.bindLoginUiCallbacks(
                        onLoginData = { updated = it },
                        onRefresh = { refreshed = true },
                    )
                    runtime.evalWithBindings(
                        buildScript(source, SourceScriptSupport.script(trimmed)),
                        bindings(values),
                    )?.let { if (it is String) it else com.google.gson.Gson().toJson(it) }.orEmpty()
                }
                SourceLoginActionResult(value, updated, refreshed)
            }
        }

    suspend fun login(source: BookSource, values: Map<String, String>): SourceLoginActionResult = execute(
        source,
        "if(typeof login === 'function'){login.apply(this);}else{throw new Error('Function login not implements!!!');}",
        values,
    )

    suspend fun saveLoginInfo(source: BookSource, values: Map<String, String>) {
        withRuntime(source, values) { _, bridge, _ ->
            if (values.isEmpty()) bridge.removeLoginInfo() else bridge.putLoginInfo(gson(values))
        }
    }

    private suspend fun <T> withRuntime(
        source: BookSource,
        values: Map<String, String>,
        block: (JsRuntime, ExploreSource, Map<String, String>) -> T,
    ): T = withContext(Dispatchers.IO) {
        withTimeout(TIMEOUT_MS) {
            val runtime = JsRuntime(host, strict = true, coroutineContext = currentCoroutineContext())
            val sourceBridge = SourceScriptSupport.source(source, sessions, host)
            runtime.bind(
                source = sourceBridge,
                baseUrl = source.url,
                cookieTag = source.url.takeIf { source.enabledCookieJar },
            )
            SourceScriptSupport.library(source, host, runtime)
            block(runtime, sourceBridge, values)
        }
    }

    private fun buildScript(source: BookSource, script: String): String = buildString {
        source.loginUrl
            ?.takeIf { it.isNotBlank() && !it.startsWith("http://") && !it.startsWith("https://") }
            ?.let {
                append(SourceScriptSupport.script(it))
                append('\n')
            }
        append(script)
    }

    private fun bindings(values: Map<String, String>): Map<String, Any?> = mapOf(
        "result" to values.toMutableMap(),
        "book" to null,
        "chapter" to null,
        "isLongClick" to false,
    )

    private fun gson(values: Map<String, String>): String = com.google.gson.Gson().toJson(values)

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
