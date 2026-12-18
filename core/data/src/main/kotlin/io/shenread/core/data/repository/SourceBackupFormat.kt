package io.shenread.core.data.repository

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.shenread.core.data.sync.syncHash
import java.util.UUID

internal data class SourceArchive(val id: String, val createdAt: Long, val safety: Boolean, val sources: JsonArray)

/** Independent, bounded archive; importing community JSON remains a separate workflow. */
internal object SourceBackupFormat {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_SOURCES = 5000
    private const val MAX_DEPTH = 64
    private const val MAX_ID_LENGTH = 4096
    private val uuid = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    fun validId(id: String): Boolean = uuid.matches(id)
    fun sources(text: String): JsonArray {
        val root = parse(text)
        require(root.isJsonArray && root.asJsonArray.size() <= MAX_SOURCES) { "书源数量超过上限或格式错误" }
        val urls = mutableSetOf<String>()
        val entries = root.asJsonArray.map { value ->
            require(value.isJsonObject) { "书源条目必须是对象" }
            val node = value.asJsonObject
            for (key in listOf("bookSourceUrl", "bookSourceName")) {
                val field = node[key]
                require(
                    field?.isJsonPrimitive == true && field.asJsonPrimitive.isString &&
                        field.asString.isNotBlank() && field.asString.length <= MAX_ID_LENGTH,
                ) { "书源名称或地址无效" }
            }
            require(urls.add(node["bookSourceUrl"].asString)) { "备份包含重复书源地址" }
            val enabled = node["enabled"]
            require(enabled?.isJsonPrimitive == true && enabled.asJsonPrimitive.isBoolean) { "书源启停状态无效" }
            node
        }.sortedBy { it["bookSourceUrl"].asString }
        return JsonArray().apply { entries.forEach { add(it) } }
    }
    fun revision(sources: JsonArray): String = syncHash(sources.toString())
    fun encode(archive: SourceArchive): String {
        require(validId(archive.id) && archive.createdAt >= 0) { "书源备份标识无效" }
        val validated = sources(archive.sources.toString())
        return JsonObject().apply {
            addProperty("archiveType", "shenread-sources")
            addProperty("version", 1)
            addProperty("id", archive.id)
            addProperty("createdAt", archive.createdAt)
            addProperty("safety", archive.safety)
            addProperty("sha256", revision(validated))
            add("sources", validated)
        }.toString().also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "书源备份超过 8 MiB 上限" } }
    }
    fun decode(text: String): SourceArchive {
        val root = parse(text).asJsonObject
        require(root["archiveType"]?.asString == "shenread-sources" && root["version"]?.asString == "1") {
            "请选择独立书源备份文件（.lgsb）"
        }
        val sources = sources(root.getAsJsonArray("sources").toString())
        require(root["sha256"]?.asString == revision(sources)) { "书源备份摘要不匹配，文件可能已损坏" }
        val id = root["id"].asString
        val createdAt = root["createdAt"].toString().toLongOrNull()
        require(validId(id) && createdAt != null && createdAt >= 0) { "书源备份标识或时间无效" }
        return SourceArchive(id, createdAt, root["safety"]?.asBoolean ?: false, sources)
    }
    fun create(sources: JsonArray, safety: Boolean = false) =
        SourceArchive(UUID.randomUUID().toString(), System.currentTimeMillis(), safety, sources)
    private fun parse(text: String): com.google.gson.JsonElement {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "书源备份超过 8 MiB 上限" }
        JsonReader(text.reader()).use { reader ->
            var depth = 0
            var roots = 0
            while (reader.peek() != JsonToken.END_DOCUMENT) {
                if (depth == 0) roots++
                when (reader.peek()) {
                    JsonToken.BEGIN_OBJECT -> {
                        reader.beginObject()
                        depth++
                    }

                    JsonToken.BEGIN_ARRAY -> {
                        reader.beginArray()
                        depth++
                    }

                    JsonToken.END_OBJECT -> {
                        reader.endObject()
                        depth--
                    }

                    JsonToken.END_ARRAY -> {
                        reader.endArray()
                        depth--
                    }

                    JsonToken.NAME -> reader.nextName()

                    JsonToken.NULL -> reader.nextNull()

                    JsonToken.BOOLEAN -> reader.nextBoolean()

                    else -> reader.nextString()
                }
                require(depth <= MAX_DEPTH && roots == 1) { "书源备份嵌套过深或包含多个根对象" }
            }
        }
        return JsonParser.parseString(text)
    }
}
