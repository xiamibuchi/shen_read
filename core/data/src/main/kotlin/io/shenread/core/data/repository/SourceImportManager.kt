package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ImportResult
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookSourceEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SourceImportItem(
    val index: Int,
    val url: String,
    val name: String,
    val json: String,
    val status: String,
    val differences: List<String>,
    val original: String?,
    val error: String? = null,
)

data class SourceImportOptions(
    val keepName: Boolean = false,
    val keepGroup: Boolean = true,
    val keepEnabled: Boolean = true,
)

/** 预览不落库；确认时在同一事务内复核快照并写入，过期预览不能覆盖后来的编辑。 */
class SourceImportManager @Inject constructor(
    private val database: ShenReadDatabase,
    private val repository: BookSourceRepository,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
) {
    suspend fun preview(json: String): List<SourceImportItem> = withContext(dispatcher) {
        val root = JsonParser.parseString(json)
        val nodes = when {
            root.isJsonArray -> root.asJsonArray.toList()

            root.isJsonObject && root.asJsonObject.has(
                "bookSources",
            ) -> root.asJsonObject["bookSources"].asJsonArray.toList()

            root.isJsonObject -> listOf(root)

            else -> error("请输入书源对象或数组")
        }
        require(nodes.isNotEmpty()) { "没有可导入的书源" }
        val seen = HashSet<String>()
        nodes.mapIndexed { index, node ->
            val obj = node.takeIf { it.isJsonObject }?.asJsonObject
            val url = obj?.string("bookSourceUrl").orEmpty()
            val name = obj?.string("bookSourceName").orEmpty()
            val existing = database.bookSourceDao().getDocument(url)
            val failure = when {
                url.isBlank() -> "缺少 bookSourceUrl"
                name.isBlank() -> "缺少 bookSourceName"
                !seen.add(url) -> "本次文件内 URL 重复，请修正后重试"
                else -> null
            }
            val old = existing?.previewNode()
            val incoming = obj?.deepCopy()?.apply {
                if (!has("enabled")) addProperty("enabled", true)
            }
            val changes = if (old == null || incoming == null) {
                emptyList()
            } else {
                (old.keySet() + incoming.keySet()).filter { old[it] != incoming[it] }
                    .map { key ->
                        "$key：${old[key]?.toString()?.take(
                            FIELD_SAMPLE,
                        ) ?: "未设置"} → ${incoming[key]?.toString()?.take(FIELD_SAMPLE) ?: "移除"}"
                    }
            }
            SourceImportItem(
                index,
                url,
                name,
                node.toString(),
                when {
                    failure != null -> "无效"
                    existing == null -> "新增"
                    changes.isEmpty() -> "相同"
                    else -> "更新"
                },
                changes,
                existing?.fingerprint(),
                failure,
            )
        }
    }

    suspend fun commit(items: List<SourceImportItem>, selected: Set<Int>, options: SourceImportOptions): ImportResult =
        withContext(dispatcher) {
            val chosen = items.filter { it.index in selected }
            require(chosen.isNotEmpty()) { "请至少选择一个有效书源" }
            require(chosen.none { it.error != null }) { "不能导入无效条目" }
            database.withTransaction {
                val array = JsonArray()
                chosen.forEach { item ->
                    val current = database.bookSourceDao().getDocument(item.url)
                    check(current?.fingerprint() == item.original) { "「${item.name}」在预览后已变更，请取消并重新导入" }
                    val node = JsonParser.parseString(item.json).asJsonObject
                    if (current != null) {
                        if (options.keepName) node.addProperty("bookSourceName", current.name)
                        if (options.keepGroup) node.addProperty("bookSourceGroup", current.groupName.orEmpty())
                        if (options.keepEnabled) node.addProperty("enabled", current.enabled)
                    }
                    array.add(node)
                }
                val result = repository.import(array.toString())
                if (!options.keepEnabled) {
                    chosen.forEach { item ->
                        val node = JsonParser.parseString(item.json).asJsonObject
                        val enabled = node["enabled"]?.let { runCatching { it.asBoolean }.getOrDefault(true) } ?: true
                        repository.setEnabled(item.url, enabled)
                    }
                }
                result
            }
        }

    private fun BookSourceEntity.previewNode(): JsonObject {
        val entity = this
        return (
            entity.rawJson?.let { runCatching { JsonParser.parseString(it).asJsonObject }.getOrNull() }
                ?: JsonObject()
            ).apply {
            addProperty("bookSourceUrl", entity.sourceUrl)
            addProperty("bookSourceName", entity.name)
            addProperty("enabled", entity.enabled)
            entity.groupName?.let { addProperty("bookSourceGroup", it) }
        }
    }

    private fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString
    private fun BookSourceEntity.fingerprint(): String = listOf(rawJson, name, groupName, enabled, updatedAt).toString()

    private companion object {
        const val FIELD_SAMPLE = 140
    }
}
