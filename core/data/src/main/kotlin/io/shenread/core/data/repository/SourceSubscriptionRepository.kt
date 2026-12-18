package io.shenread.core.data.repository

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.data.source.SOURCE_DOWNLOAD_LIMIT_BYTES
import io.shenread.core.data.source.SOURCE_DOWNLOAD_LIMIT_MIB
import io.shenread.core.datastore.SourceSubscriptionStore
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

data class SourceSubscription(
    val name: String,
    val url: String,
    val updatedAt: Long,
    val result: String,
    val autoEnabled: Boolean = true,
    val lastSuccessAt: Long = 0,
    val pendingJson: String? = null,
    val acceptedDigest: String? = null,
    val baselineJson: String? = null,
)

data class SourceSubscriptionCandidate(val json: String, val digest: String)
data class SourceSubscriptionCheckResult(val checked: Int, val failed: Int)

/** Background work applies baseline-safe changes and retains all conflicts for the normal import preview. */
@Singleton
class SourceSubscriptionRepository @Inject constructor(
    private val store: SourceSubscriptionStore,
    private val sources: BookSourceRepository,
    private val remote: RemoteSourceFetcher,
    private val autoMerger: SourceSubscriptionAutoMerger? = null,
    @IoDispatcher private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val refreshMutex = Mutex()
    val subscriptions = store.json.distinctUntilChanged().map(::decode).flowOn(io)
    val autoSettings = store.autoSettings
    suspend fun saveAutoSettings(settings: SourceSubscriptionAutoSettings) = store.saveAutoSettings(settings)

    suspend fun setAutoEnabled(url: String, enabled: Boolean) = withContext(io) {
        store.update {
            encode(decode(it).map { entry -> if (entry.url == url) entry.copy(autoEnabled = enabled) else entry })
        }
    }

    suspend fun save(name: String, url: String, originalUrl: String? = null) = withContext(io) {
        val address = url.trim()
        val uri = URI(address)
        require(uri.scheme in setOf("https", "http") && !uri.host.isNullOrBlank()) {
            "请输入有效的 HTTP(S) 书源 JSON 地址"
        }
        require(name.isNotBlank()) { "订阅名称不能为空" }
        store.update { json ->
            val entries = decode(json)
            require(entries.none { it.url == address && it.url != originalUrl }) { "订阅地址已存在" }
            val current = entries.firstOrNull { it.url == originalUrl && it.url == address }
            val entry = current?.copy(name = name.trim()) ?: SourceSubscription(name.trim(), address, 0, "尚未更新")
            encode(entries.filterNot { it.url == originalUrl } + entry)
        }
    }

    suspend fun delete(url: String) = withContext(io) {
        store.update { encode(decode(it).filterNot { entry -> entry.url == url }) }
    }

    suspend fun download(url: String): String = remote.fetch(url) ?: error("下载失败，请检查网络或订阅地址后重试")

    suspend fun pending(url: String): SourceSubscriptionCandidate? = withContext(io) {
        subscriptions.first().firstOrNull { it.url == url }?.pendingJson?.let { candidate(it) }
    }

    suspend fun prepareCandidate(json: String): SourceSubscriptionCandidate = withContext(io) { candidate(json) }

    /** Hash the exact previewed payload so a newer background candidate cannot be accidentally cleared. */
    fun candidate(json: String): SourceSubscriptionCandidate {
        require(json.toByteArray(Charsets.UTF_8).size <= SOURCE_DOWNLOAD_LIMIT_BYTES) {
            "订阅文件超过 $SOURCE_DOWNLOAD_LIMIT_MIB MiB，请拆分后重试"
        }
        validateJsonDepth(json)
        val root = JsonParser.parseString(json)
        val nodes = when {
            root.isJsonArray -> root.asJsonArray.toList()

            root.isJsonObject && root.asJsonObject.has("bookSources") ->
                root.asJsonObject["bookSources"].asJsonArray.toList()

            root.isJsonObject -> listOf(root)

            else -> error("订阅必须包含书源对象或数组")
        }
        require(nodes.isNotEmpty() && nodes.size <= MAX_SOURCES) { "订阅没有有效书源或数量超过 5000 个" }
        val seen = mutableSetOf<String>()
        val normalized = nodes.map { node ->
            require(node.isJsonObject) { "订阅包含无效书源条目" }
            val source = node.asJsonObject.deepCopy()
            val url = source.get("bookSourceUrl")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
            val name = source.get("bookSourceName")
                ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
            require(url.isNotBlank() && name.isNotBlank() && seen.add(url)) { "订阅包含空名称、空标识或重复书源" }
            validateRules(source)
            if (!source.has("enabled")) source.addProperty("enabled", true)
            require(source["enabled"].isJsonPrimitive && source["enabled"].asJsonPrimitive.isBoolean) { "书源启停状态必须是布尔值" }
            source
        }.sortedBy { it.get("bookSourceUrl").asString }
        val canonical = canonicalJson(JsonArray().apply { normalized.forEach(::add) }).toString()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return SourceSubscriptionCandidate(canonical, digest)
    }

    suspend fun markApplied(url: String, payload: String, selectedUrls: Set<String>) = withContext(io) {
        val applied = candidate(payload)
        store.update { raw ->
            encode(
                decode(raw).map { entry ->
                    if (entry.url != url) {
                        entry
                    } else {
                        val nodes = sourceNodes(applied.json)
                        val baseline = sourceNodes(entry.baselineJson) + nodes.filterKeys { it in selectedUrls }
                        val remaining = entry.pendingJson?.let { pending ->
                            val pendingNodes = sourceNodes(pending)
                            sourceArray(
                                pendingNodes.filter { (key, value) ->
                                    key !in selectedUrls ||
                                        nodes[key]?.let(::coreSourceDefinition) != coreSourceDefinition(value)
                                }.values,
                            ).takeUnless { it == "[]" }
                        }
                        entry.copy(
                            acceptedDigest = applied.digest,
                            pendingJson = remaining,
                            baselineJson = sourceArray(baseline.values),
                            updatedAt = System.currentTimeMillis(),
                            result = if (remaining == null) "更新已确认应用" else "已应用所选书源；另有更新待确认",
                        )
                    }
                },
            )
        }
    }

    suspend fun checkAutomatically(): SourceSubscriptionCheckResult = withContext(io) {
        refreshMutex.withLock {
            if (!autoSettings.first().enabled) return@withLock SourceSubscriptionCheckResult(0, 0)
            var checked = 0
            var failed = 0
            for (entry in subscriptions.first().filter { it.autoEnabled }) {
                currentCoroutineContext().ensureActive()
                if (!autoSettings.first().enabled) break
                val outcome = runCatching { withTimeout(AUTO_TIMEOUT_MS) { checkCandidate(entry.url) } }
                val error = outcome.exceptionOrNull()
                if (error is kotlinx.coroutines.CancellationException &&
                    error !is kotlinx.coroutines.TimeoutCancellationException
                ) {
                    throw error
                }
                if (error != null) {
                    failed++
                    recordResult(entry.url, "自动更新检查失败：${error.message ?: "请稍后重试"}；已有规则和待确认更新保留")
                }
                checked++
            }
            SourceSubscriptionCheckResult(checked, failed)
        }
    }

    private suspend fun checkCandidate(url: String) {
        val entries = subscriptions.first()
        val entry = entries.firstOrNull { it.url == url && it.autoEnabled } ?: return
        val downloaded = candidate(download(url))
        // Persist the candidate before applying anything: cancellation or a stale preview cannot lose the update.
        currentCoroutineContext().ensureActive()
        store.update { raw ->
            encode(
                decode(raw).map { current ->
                    if (current.url == url && current.autoEnabled) {
                        current.copy(pendingJson = downloaded.json)
                    } else {
                        current
                    }
                },
            ).also {
                require(it.toByteArray(Charsets.UTF_8).size <= MAX_TOTAL_BYTES) {
                    "订阅缓存总量超过 32 MiB，请先处理已有更新"
                }
            }
        }
        if (!autoSettings.first().enabled || subscriptions.first().none { it.url == url && it.autoEnabled }) return
        val others = entries.filter { it.url != url }.flatMap { listOfNotNull(it.baselineJson, it.pendingJson) }
        val merged = checkNotNull(autoMerger) { "自动更新组件未初始化" }.merge(downloaded.json, entry.baselineJson, others)
        currentCoroutineContext().ensureActive()
        store.update { raw ->
            encode(
                decode(raw).map { current ->
                    if (current.url != url) {
                        current
                    } else {
                        val baseline = sourceNodes(current.baselineJson) + sourceNodes(merged.applied)
                        val pendingCount = sourceNodes(merged.pending).size
                        val status = if (pendingCount == 0) "无冲突" else "$pendingCount 个冲突待确认"
                        current.copy(
                            updatedAt = System.currentTimeMillis(),
                            lastSuccessAt = System.currentTimeMillis(),
                            pendingJson = merged.pending.takeUnless { it == "[]" },
                            baselineJson = sourceArray(baseline.values),
                            acceptedDigest = downloaded.digest,
                            result = "自动更新 ${merged.changed} 个书源；$status",
                        )
                    }
                },
            )
        }
    }

    private fun validateRules(source: JsonObject) {
        listOf("ruleSearch", "ruleExplore", "ruleBookInfo", "ruleToc", "ruleContent").forEach { key ->
            val raw = source[key] ?: return@forEach
            if (raw.isJsonNull) return@forEach
            val value = if (raw.isJsonPrimitive && raw.asJsonPrimitive.isString) {
                if (raw.asString.isBlank()) return@forEach
                validateJsonDepth(raw.asString)
                JsonParser.parseString(raw.asString)
            } else {
                raw
            }
            require(value.isJsonObject) { "$key 必须是规则对象" }
            source.add(key, value)
        }
    }

    private fun validateJsonDepth(text: String) {
        com.google.gson.stream.JsonReader(text.reader()).use { reader ->
            var depth = 0
            while (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                when (reader.peek()) {
                    com.google.gson.stream.JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        depth++
                    }

                    com.google.gson.stream.JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        depth++
                    }

                    com.google.gson.stream.JsonToken.END_OBJECT -> {
                        reader.endObject()
                        depth--
                    }

                    com.google.gson.stream.JsonToken.END_ARRAY -> {
                        reader.endArray()
                        depth--
                    }

                    com.google.gson.stream.JsonToken.NAME -> reader.nextName()

                    com.google.gson.stream.JsonToken.STRING,
                    com.google.gson.stream.JsonToken.NUMBER,
                    -> reader.nextString()

                    com.google.gson.stream.JsonToken.BOOLEAN -> reader.nextBoolean()

                    com.google.gson.stream.JsonToken.NULL -> reader.nextNull()

                    else -> error("订阅 JSON 格式无效，请检查文件")
                }
                require(depth <= MAX_JSON_DEPTH) { "订阅规则嵌套超过 64 层，请检查文件" }
            }
        }
    }

    private fun canonicalJson(value: com.google.gson.JsonElement, depth: Int = 0): com.google.gson.JsonElement {
        require(depth <= MAX_JSON_DEPTH) { "订阅规则嵌套过深，请检查文件" }
        return when {
            value.isJsonObject -> JsonObject().apply {
                value.asJsonObject.keySet().sorted().forEach {
                    add(it, canonicalJson(value.asJsonObject[it], depth + 1))
                }
            }

            value.isJsonArray -> JsonArray().apply {
                value.asJsonArray.forEach { add(canonicalJson(it, depth + 1)) }
            }

            else -> value
        }
    }

    suspend fun recordResult(url: String, result: String) = withContext(io) {
        store.update { json ->
            encode(
                decode(json).map {
                    if (it.url == url) it.copy(updatedAt = System.currentTimeMillis(), result = result) else it
                },
            )
        }
    }

    // 每条订阅独立记录失败，让更新全部可以继续处理下一条。
    @Suppress("TooGenericExceptionCaught")
    suspend fun refresh(url: String) = refreshMutex.withLock {
        if (subscriptions.first().none { it.url == url }) return@withLock
        val result = try {
            val json = remote.fetch(url) ?: error("下载失败，请检查网络或订阅地址后重试")
            val imported = sources.import(json)
            require(imported.imported > 0) { imported.failures.firstOrNull() ?: "订阅未包含有效书源" }
            "导入 ${imported.imported} 个，跳过 ${imported.skipped} 个，失败 ${imported.failures.size} 个"
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            "更新失败：${error.message}"
        }
        store.update { json ->
            encode(
                decode(json).map {
                    if (it.url == url) it.copy(updatedAt = System.currentTimeMillis(), result = result) else it
                },
            )
        }
    }

    private fun decode(json: String): List<SourceSubscription> = JsonParser.parseString(json).asJsonArray.map {
        val node = it.asJsonObject
        SourceSubscription(
            node.get("name").asString,
            node.get("url").asString,
            node.get("updatedAt").asLong,
            node.get("result").asString,
            node.get("autoEnabled")?.asBoolean ?: true,
            node.get("lastSuccessAt")?.asLong ?: 0,
            node.get("pendingJson")?.takeUnless { it.isJsonNull }?.asString,
            node.get("acceptedDigest")?.takeUnless { it.isJsonNull }?.asString,
            node.get("baselineJson")?.takeUnless { it.isJsonNull }?.asString,
        )
    }

    private fun encode(entries: List<SourceSubscription>): String = JsonArray().apply {
        entries.forEach { entry ->
            add(
                JsonObject().apply {
                    addProperty("name", entry.name)
                    addProperty("url", entry.url)
                    addProperty("updatedAt", entry.updatedAt)
                    addProperty("result", entry.result)
                    addProperty("autoEnabled", entry.autoEnabled)
                    addProperty("lastSuccessAt", entry.lastSuccessAt)
                    entry.pendingJson?.let { addProperty("pendingJson", it) }
                    entry.acceptedDigest?.let { addProperty("acceptedDigest", it) }
                    entry.baselineJson?.let { addProperty("baselineJson", it) }
                },
            )
        }
    }.toString().also {
        require(it.toByteArray(Charsets.UTF_8).size <= MAX_TOTAL_BYTES) {
            "订阅缓存总量超过 32 MiB，请先处理或删除已有订阅"
        }
    }

    private companion object {
        const val MAX_TOTAL_BYTES = 32 * 1024 * 1024
        const val MAX_SOURCES = 5000
        const val AUTO_TIMEOUT_MS = 90_000L
        const val MAX_JSON_DEPTH = 64
    }
}
