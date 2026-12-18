package io.shenread.core.data.source

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.model.source.ContentSource
import java.net.URI

data class ContentImportPreview(val sources: List<ContentSource>, val issues: List<String>)

/** Read/write the original rule object, including fields unknown to this version. */
object ContentSourceCodec {
    private const val MAX_IMPORT_BYTES = 8 * 1024 * 1024
    private const val MAX_SOURCES = 5000
    private val intervals = listOf(0, 1, 3, 6, 12, 24)

    fun bookSource(source: ContentSource): io.shenread.core.model.source.BookSource {
        val node = JsonParser.parseString(source.rawJson).asJsonObject
        return io.shenread.core.model.source.BookSource(
            source.sourceUrl, source.sourceName, rawJson = encode(source, portable = true).toString(),
            jsLib = node.text("jsLib"), header = node.text("header"), loginUrl = node.text("loginUrl"),
            loginUi = node.text("loginUi"), loginCheckJs = node.text("loginCheckJs"),
            concurrentRate = node.text("concurrentRate"), enabledCookieJar = node.flag("enabledCookieJar", true),
            coverDecodeJs = node.text("coverDecodeJs"),
        )
    }

    fun inspect(json: String): ContentImportPreview {
        require(json.toByteArray().size <= MAX_IMPORT_BYTES) { "内容订阅文件超过 8 MiB" }
        val root = JsonParser.parseString(json)
        val nodes = when {
            root.isJsonArray -> root.asJsonArray.toList()

            root.isJsonObject && root.asJsonObject.has(
                "rssSources",
            ) -> root.asJsonObject["rssSources"].asJsonArray.toList()

            else -> listOf(root)
        }
        require(nodes.size <= MAX_SOURCES) { "条目超过 5000 个" }
        val valid = mutableListOf<ContentSource>()
        val issues = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        nodes.forEachIndexed { index, node ->
            runCatching {
                val source = parse(node.toString()).single()
                require(seen.add(source.sourceUrl)) { "重复的订阅地址" }
                source
            }.onSuccess { valid += it }.onFailure { issues += "第 ${index + 1} 项：${it.message}" }
        }
        return ContentImportPreview(valid, issues)
    }
    fun parse(json: String): List<ContentSource> {
        require(json.toByteArray().size <= MAX_IMPORT_BYTES) { "内容订阅文件超过 8 MiB" }
        val parsed = JsonParser.parseString(json)
        val nodes = when {
            parsed.isJsonArray -> parsed.asJsonArray.toList()

            parsed.isJsonObject && parsed.asJsonObject.has(
                "rssSources",
            ) -> parsed.asJsonObject["rssSources"].asJsonArray.toList()

            parsed.isJsonObject -> listOf(parsed)

            else -> error("请选择内容订阅 JSON 对象或数组")
        }
        require(nodes.isNotEmpty() && nodes.size <= MAX_SOURCES) { "请选择 1 至 5000 个订阅源" }
        val sources = nodes.map { node ->
            val obj = node.asJsonObject
            val url = requireNotNull(obj.text("sourceUrl")) { "内容订阅缺少 sourceUrl" }.trim()
            val uri = URI(url)
            require(uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()) { "内容订阅地址必须是 HTTP(S)" }
            val local = obj.getAsJsonObject("_shenread") ?: JsonObject()
            ContentSource(
                sourceUrl = url, sourceName = obj.text("sourceName")?.ifBlank { url } ?: url,
                rawJson = obj.toString(), enabled = obj.flag("enabled", true),
                sourceIcon = obj.text("sourceIcon").orEmpty(),
                articleStyle =
                    obj.number("articleStyle").takeIf { it in 0..4 } ?: 0,
                group = obj.text("sourceGroup").orEmpty(), order = obj.number("customOrder"),
                pinned = local.flag("pinned"), autoUpdate = local.flag("autoUpdate", true),
                intervalHours = local.number("intervalHours").takeIf { it in intervals } ?: 0,
                updateCategories = local.getAsJsonArray("categories")?.map { it.asString }.orEmpty(),
                offlinePolicy = local.text("offlinePolicy")?.takeIf {
                    it in listOf("NONE", "BODY", "IMAGES", "FULL")
                } ?: "NONE",
                downloadLimit = local.number("downloadLimit").takeIf { it in 1..100 } ?: 20,
                wifiOnly = local.flag("wifiOnly", true),
                lastAttemptAt = local.get("lastAttemptAt")?.asLong ?: 0,
                failureCount = local.number("failureCount"),
                cacheLimitMiB = local.number("cacheLimitMiB").coerceIn(0, 2048),
                cachedCategories = local.getAsJsonArray("cachedCategories")?.map {
                    io.shenread.core.model.source.ContentCategory(
                        it.asJsonObject["name"].asString,
                        it.asJsonObject["url"].asString,
                    )
                }.orEmpty(),
            )
        }
        require(sources.distinctBy { it.sourceUrl }.size == sources.size) { "规则中包含重复的订阅地址" }
        return sources
    }

    fun encode(source: ContentSource, portable: Boolean = false): JsonObject =
        JsonParser.parseString(source.rawJson).asJsonObject.deepCopy().apply {
            addProperty("sourceUrl", source.sourceUrl)
            addProperty("sourceName", source.sourceName)
            addProperty("sourceIcon", source.sourceIcon)
            addProperty("articleStyle", source.articleStyle)
            addProperty("sourceGroup", source.group)
            addProperty("customOrder", source.order)
            addProperty("enabled", source.enabled)
            if (portable) {
                remove("_shenread")
            } else {
                add(
                    "_shenread",
                    JsonObject().apply {
                        addProperty("pinned", source.pinned)
                        addProperty("autoUpdate", source.autoUpdate)
                        addProperty("intervalHours", source.intervalHours)
                        addProperty("offlinePolicy", source.offlinePolicy)
                        addProperty("downloadLimit", source.downloadLimit)
                        addProperty("wifiOnly", source.wifiOnly)
                        addProperty("lastAttemptAt", source.lastAttemptAt)
                        addProperty("failureCount", source.failureCount)
                        addProperty("cacheLimitMiB", source.cacheLimitMiB)
                        add(
                            "cachedCategories",
                            JsonArray().apply {
                                source.cachedCategories.forEach {
                                    add(
                                        JsonObject().apply {
                                            addProperty("name", it.name)
                                            addProperty("url", it.url)
                                        },
                                    )
                                }
                            },
                        )
                        add("categories", JsonArray().apply { source.updateCategories.forEach { add(it) } })
                    },
                )
            }
        }
}
