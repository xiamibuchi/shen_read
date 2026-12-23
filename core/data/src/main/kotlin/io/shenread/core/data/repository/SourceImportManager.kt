package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.contracts.repository.ImportResult
import io.shenread.core.data.source.SourceCleanupVerdict
import io.shenread.core.data.source.isCurrent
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
    val removed: Boolean = false,
    val priorVerdict: SourceCleanupVerdict? = null,
    val listedAsChecked: Boolean = false,
)

data class SourceImportOptions(
    val keepName: Boolean = false,
    val keepGroup: Boolean = true,
    val keepEnabled: Boolean = true,
    val restoreRemoved: Boolean = false,
)

/** 预览不落库；确认时在同一事务内复核快照并写入，过期预览不能覆盖后来的编辑。 */
class SourceImportManager @Inject constructor(
    private val database: ShenReadDatabase,
    private val repository: BookSourceRepository,
    @IoDispatcher private val dispatcher: CoroutineDispatcher,
    private val sessions: SourceSessionRepository? = null,
) {
    private val dao get() = database.bookSourceDao()

    private fun importNodes(json: String): List<com.google.gson.JsonElement> {
        val root = JsonParser.parseString(json)
        return when {
            root.isJsonArray -> root.asJsonArray.toList()

            root.isJsonObject && root.asJsonObject.has(
                "bookSources",
            ) -> root.asJsonObject["bookSources"].asJsonArray.toList()

            root.isJsonObject -> listOf(root)

            else -> error("请输入书源对象或数组")
        }
    }

    suspend fun preview(json: String): List<SourceImportItem> = withContext(dispatcher) {
        val nodes = importNodes(json)
        require(nodes.isNotEmpty()) { "没有可导入的书源" }
        val seen = HashSet<String>()
        val checked = sessions?.checkStates?.value.orEmpty()
        val checkedAddresses = sessions?.checkedAddresses().orEmpty()
        nodes.mapIndexed { index, node ->
            val obj = node.takeIf { it.isJsonObject }?.asJsonObject?.deepCopy()
            val url = obj?.string("bookSourceUrl").orEmpty().trim()
            val name = obj?.string("bookSourceName").orEmpty()
            if (url.isNotEmpty()) obj?.addProperty("bookSourceUrl", url)
            val existing = dao.getDocument(url)
            val failure = when {
                url.isBlank() -> "缺少 bookSourceUrl"
                name.isBlank() -> "缺少 bookSourceName"
                !seen.add(url) -> "已跳过本次文件内同地址的重复条目"
                else -> null
            }
            val old = existing?.previewNode()
            val incoming = obj?.deepCopy()?.apply {
                if (!has("enabled")) addProperty("enabled", true)
            }
            val definition = (obj ?: node).toString()
            val prior = checked[url]?.takeIf { it.verdict != null && failure == null }?.let { summary ->
                runCatching { RoomBookSourceRepository.parseSourceDefinition(definition) }.getOrNull()
                    ?.takeIf(summary::isCurrent)?.let { summary.verdict }
            }
            val changes = fieldChanges(old, incoming)
            SourceImportItem(
                index,
                url,
                name,
                definition,
                when {
                    failure != null -> "无效"
                    existing?.removed == true -> "已移除"
                    existing == null -> "新增"
                    changes.isEmpty() -> "相同"
                    else -> "更新"
                },
                changes,
                existing?.fingerprint(),
                failure,
                existing?.removed == true,
                prior,
                url in checkedAddresses,
            )
        }
    }

    private fun fieldChanges(old: JsonObject?, incoming: JsonObject?): List<String> {
        if (old == null || incoming == null) return emptyList()
        return (old.keySet() + incoming.keySet()).filter { old[it] != incoming[it] }.map { key ->
            val before = old[key]?.toString()?.take(FIELD_SAMPLE) ?: "未设置"
            val after = incoming[key]?.toString()?.take(FIELD_SAMPLE) ?: "移除"
            "$key：$before → $after"
        }
    }

    suspend fun commit(items: List<SourceImportItem>, selected: Set<Int>, options: SourceImportOptions): ImportResult =
        save(items, selected, options, emptySet())

    suspend fun setRemoved(urls: Set<String>, removed: Boolean) = withContext(dispatcher) {
        database.withTransaction {
            urls.forEach { dao.setRemoved(it, removed) }
        }
    }

    suspend fun save(
        items: List<SourceImportItem>,
        selected: Set<Int>,
        options: SourceImportOptions,
        archiveFailed: Set<Int>,
    ): ImportResult = withContext(dispatcher) {
        val chosen = items.filter { it.index in selected && (options.restoreRemoved || !it.removed) }
        val archive = items.filter { it.index in archiveFailed && it.original == null && it.index !in selected }
        require(selected.isNotEmpty() || archive.isNotEmpty()) { "请至少选择一个可应用的书源" }
        require(chosen.none { it.error != null }) { "不能导入无效条目" }
        database.withTransaction {
            archive.forEach { archiveNewDefinition(it) }
            val result = if (chosen.isEmpty()) ImportResult(0, 0, emptyList()) else applySelected(chosen, options)
            result.copy(skipped = result.skipped + selected.size - chosen.size)
        }
    }

    private suspend fun archiveNewDefinition(item: SourceImportItem) {
        if (dao.getDocument(item.url) != null) return
        val added = repository.import(item.json)
        check(added.imported == 1) { "无法保留失效书源：${item.name}" }
        dao.setRemoved(item.url, true)
    }

    private suspend fun applySelected(items: List<SourceImportItem>, options: SourceImportOptions): ImportResult {
        val array = JsonArray()
        val definitions = items.map { item ->
            val current = dao.getDocument(item.url)
            check(current?.fingerprint() == item.original) { "「${item.name}」在预览后已变更，请取消并重新导入" }
            if (item.removed) dao.setRemoved(item.url, false)
            val node = JsonParser.parseString(item.json).asJsonObject
            if (current != null) {
                if (options.keepName) node.addProperty("bookSourceName", current.name)
                if (options.keepGroup) node.addProperty("bookSourceGroup", current.groupName.orEmpty())
                if (options.keepEnabled) node.addProperty("enabled", current.enabled)
            }
            array.add(node)
            item.url to node
        }
        val result = repository.import(array.toString())
        if (!options.keepEnabled) {
            definitions.forEach { (url, node) ->
                val enabled = node["enabled"]?.let { runCatching { it.asBoolean }.getOrDefault(true) } ?: true
                repository.setEnabled(url, enabled)
            }
        }
        return result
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
    private fun BookSourceEntity.fingerprint(): String =
        listOf(rawJson, name, groupName, enabled, updatedAt, removed).toString()

    private companion object {
        const val FIELD_SAMPLE = 140
    }
}

