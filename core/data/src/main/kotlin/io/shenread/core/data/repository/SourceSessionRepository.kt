package io.shenread.core.data.repository

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.source.CookieStore
import io.shenread.core.data.source.SourceCheckResult
import io.shenread.core.data.source.SourceCheckSummary
import io.shenread.core.data.source.SourceCleanupVerdict
import io.shenread.core.data.source.summary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** 本地登录态和变量初值，不随书源导入／订阅覆盖，也不进入书源导出文件。 */
@Singleton
class SourceSessionRepository @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("source_sessions", Context.MODE_PRIVATE)
    private val _checkStates = MutableStateFlow(readCheckStates())
    val checkStates = _checkStates.asStateFlow()

    fun checkedAddresses(): Set<String> = preferences.getStringSet("checked-addresses", emptySet()).orEmpty().toSet()

    @Synchronized
    fun addCheckedAddresses(addresses: Set<String>): Int {
        val previous = checkedAddresses()
        val updated = previous + addresses
        check(preferences.edit().putStringSet("checked-addresses", updated).commit()) { "地址清单保存失败，请重试" }
        return updated.size - previous.size
    }

    init {
        synchronized(CookieStore) {
            if (CookieStore.onChanged == null) {
                val saved = preferences.getString("cookies", null)
                saved?.let { restoreCookies(it) }
                CookieStore.onChanged = { persistCookies() }
            }
        }
    }

    fun cookies(sourceUrl: String): String = CookieStore.snapshot(sourceUrl).joinToString("\n") { cookie ->
        val scheme = if (cookie.secure) "https" else "http"
        "$scheme://${cookie.domain}${cookie.path} | $cookie"
    }

    /** 每行 URL + Tab + Set-Cookie，保留域、路径、过期和安全属性。先整份校验，再替换。 */
    fun saveCookies(sourceUrl: String, text: String) {
        val parsed = text.lineSequence().filter { it.isNotBlank() }.map { line ->
            val pieces = if ('\t' in line) line.split('\t', limit = 2) else line.split(" | ", limit = 2)
            require(pieces.size == 2) { "Cookie 每行格式：URL | Set-Cookie" }
            val url = pieces[0].trim().toHttpUrlOrNull() ?: error("Cookie URL 无效")
            Cookie.parse(url, pieces[1].trim()) ?: error("Cookie 格式无效")
        }.toList()
        CookieStore.replace(sourceUrl, parsed)
    }

    fun clearCookies(sourceUrl: String) = CookieStore.clear(sourceUrl)

    fun checkHistory(sourceUrl: String): String = preferences.getString("check:$sourceUrl", "").orEmpty()
    fun saveCheck(sourceUrl: String, summary: String) {
        preferences.edit().putString("check:$sourceUrl", summary).apply()
    }

    /** Store completed results only: cancelling a new check preserves the previous status. */
    @Synchronized
    fun saveCheckResult(result: SourceCheckResult) {
        val summary = result.summary()
        val json = com.google.gson.Gson().toJson(summary)
        check(preferences.edit().putString("check-state:${result.url}", json).commit()) {
            "检查状态保存失败，请重试"
        }
        _checkStates.value = _checkStates.value + (result.url to summary)
    }

    private fun readCheckStates(): Map<String, SourceCheckSummary> = preferences.all.mapNotNull { (key, value) ->
        if (!key.startsWith("check-state:") || value !is String) return@mapNotNull null
        runCatching {
            val node = JsonParser.parseString(value).asJsonObject
            key.removePrefix("check-state:") to SourceCheckSummary(
                node.get("passed").asBoolean,
                node.get("checkedAt").asLong,
                node.get("elapsedMs").asLong,
                node.get("message").asString,
                node.get("sourceFingerprint")?.takeUnless { it.isJsonNull }?.asString,
                node.get("inconclusive")?.asBoolean ?: false,
                node.get("verdict")?.asString?.let(SourceCleanupVerdict::valueOf),
                node.get("sourceRevision")?.asLong,
            )
        }.getOrNull()
    }.toMap()

    fun variables(sourceUrl: String): Map<String, String> {
        val raw = preferences.getString("variables:$sourceUrl", "{}") ?: "{}"
        return parseVariables(raw)
    }

    fun bookVariables(key: String): Map<String, String> =
        parseVariables(preferences.getString("book-variables:$key", "{}") ?: "{}")

    fun saveBookVariables(key: String, values: Map<String, String>) {
        preferences.edit().putString("book-variables:$key", com.google.gson.Gson().toJson(values)).apply()
    }

    fun exploreValues(sourceUrl: String): Map<String, String> =
        parseVariables(preferences.getString("explore-values:$sourceUrl", "{}") ?: "{}")

    fun saveExploreValues(sourceUrl: String, values: Map<String, String>) {
        preferences.edit().putString("explore-values:$sourceUrl", com.google.gson.Gson().toJson(values)).apply()
    }

    fun exploreCache(key: String): String? = preferences.getString("explore-cache:$key", null)

    fun saveExploreCache(key: String, value: String?) {
        preferences.edit().apply {
            if (value == null) remove("explore-cache:$key") else putString("explore-cache:$key", value)
        }.apply()
    }

    @Synchronized
    fun putVariable(sourceUrl: String, key: String, value: String) {
        saveVariables(sourceUrl, com.google.gson.Gson().toJson(variables(sourceUrl) + (key to value)))
    }

    @Synchronized
    fun saveVariables(sourceUrl: String, json: String) {
        val parsed = parseVariables(json)
        val node = JsonObject().apply { parsed.forEach { (key, value) -> addProperty(key, value) } }
        check(preferences.edit().putString("variables:$sourceUrl", node.toString()).commit()) { "变量保存失败，请重试" }
    }

    private fun parseVariables(json: String): Map<String, String> {
        val root = JsonParser.parseString(json)
        require(root.isJsonObject) { "变量必须是 JSON 对象" }
        return root.asJsonObject.entrySet().associate { (key, value) ->
            require(key.isNotBlank() && value.isJsonPrimitive && value.asJsonPrimitive.isString) { "变量名不能为空，值必须是字符串" }
            key to value.asString
        }
    }

    private fun persistCookies() = synchronized(CookieStore) {
        val root = JsonObject()
        CookieStore.snapshotAll().forEach { (tag, cookies) ->
            root.add(
                tag,
                JsonArray().apply {
                    cookies.forEach { cookie ->
                        val scheme = if (cookie.secure) "https" else "http"
                        add(
                            JsonObject().apply {
                                addProperty("url", "$scheme://${cookie.domain}${cookie.path}")
                                addProperty("cookie", cookie.toString())
                            },
                        )
                    }
                },
            )
        }
        preferences.edit().putString("cookies", root.toString()).apply()
    }

    private fun restoreCookies(json: String) {
        runCatching {
            JsonParser.parseString(json).asJsonObject.entrySet().forEach { (tag, entries) ->
                val cookies = entries.asJsonArray.mapNotNull { entry ->
                    val node = entry.asJsonObject
                    val url = node["url"].asString.toHttpUrlOrNull()
                    url?.let { Cookie.parse(it, node["cookie"].asString) }
                }
                CookieStore.save(tag, cookies)
            }
        }
    }
}

