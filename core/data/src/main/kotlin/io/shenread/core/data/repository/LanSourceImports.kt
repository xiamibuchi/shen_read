package io.shenread.core.data.repository

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import io.shenread.core.contracts.repository.*
import io.shenread.core.model.source.SourceBackupRestoreMode
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

/** Community JSON is normalized into the existing transactional backup-preview workflow. */
internal class LanSourceImports(
    private val root: File,
    private val backups: SourceBackupRepository,
    private val now: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, backups: SourceBackupRepository) :
        this(File(context.cacheDir, "lan-source-imports"), backups)

    private data class Preview(val owner: String, val token: String, val expiresAt: Long)
    private val previews = linkedMapOf<String, Preview>()
    private val lock = Mutex()

    suspend fun prepare(peer: String, json: String): LanSourceImportPreview = lock.withLock {
        for ((id, old) in previews.toMap()) {
            if (old.expiresAt <= now() && previews.remove(id, old)) backups.discard(old.token)
        }
        require(previews.size < MAX_PREVIEWS) { "待恢复预览过多，请稍后重试" }
        val array = normalize(json)
        val archive = SourceBackupFormat.encode(SourceBackupFormat.create(array))
        check(root.isDirectory || root.mkdirs()) { "无法创建书源预览目录" }
        val file = File(root, UUID.randomUUID().toString() + ".lgsb")
        try {
            file.writeText(archive)
            val prepared = backups.prepare(file.toURI().toString())
            val id = UUID.randomUUID().toString()
            previews[id] = Preview(peer, prepared.id, now() + PREVIEW_MS)
            LanSourceImportPreview(
                id,
                "新增 ${prepared.added} 个，同地址变化 ${prepared.changed} 个；默认保留本机同地址书源",
                prepared.entries.map { LanSourceImportEntry(it.url, it.name, it.existing, it.changed) },
            )
        } finally {
            file.delete()
        }
    }
    suspend fun commit(peer: String, id: String, overwrite: Boolean): Map<String, Any?> = lock.withLock {
        val preview = previews[id]?.takeIf { it.owner == peer }
            ?: throw LanFailure(LanErrorCode.PREVIEW_STALE, "导入预览不存在或已使用，请重新选择文件")
        if (preview.expiresAt <= now()) {
            previews.remove(id)
            backups.discard(preview.token)
            throw LanFailure(LanErrorCode.PREVIEW_STALE, "导入预览已过期，请重新选择文件")
        }
        val mode = if (overwrite) SourceBackupRestoreMode.UPDATE_MATCHING else SourceBackupRestoreMode.KEEP_EXISTING
        val result = backups.restore(preview.token, mode)
        previews.remove(id, preview)
        mapOf("added" to result.added, "updated" to result.updated, "safetyId" to result.safetyId)
    }
    private fun normalize(text: String): JsonArray {
        require(text.toByteArray(Charsets.UTF_8).size <= SourceBackupFormat.MAX_BYTES) { "书源 JSON 超过 8 MiB" }
        checkDepth(text)
        val root = JsonParser.parseString(text)
        val entries = when {
            root.isJsonArray -> root.asJsonArray

            root.isJsonObject && root.asJsonObject["bookSources"]?.isJsonArray == true ->
                root.asJsonObject["bookSources"].asJsonArray

            root.isJsonObject -> JsonArray().apply { add(root) }

            else -> error("请选择书源对象或书源数组 JSON")
        }
        require(entries.size() in 1..MAX_SOURCES) { "每次最多导入 5000 个书源" }
        val normalized = JsonArray().apply {
            entries.forEach { entry ->
                require(entry.isJsonObject) { "书源条目必须是对象" }
                val node = entry.asJsonObject.deepCopy()
                if (!node.has("enabled")) node.addProperty("enabled", true)
                add(node)
            }
        }
        return SourceBackupFormat.sources(normalized.toString())
    }
    internal fun checkDepth(text: String) {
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
                require(depth <= MAX_DEPTH && roots == 1) { "JSON 嵌套过深或包含多个根对象" }
            }
        }
    }
    private companion object {
        const val MAX_PREVIEWS = 32
        const val PREVIEW_MS = 30 * 60 * 1000L
        const val MAX_DEPTH = 64
        const val MAX_SOURCES = 5000
    }
}
