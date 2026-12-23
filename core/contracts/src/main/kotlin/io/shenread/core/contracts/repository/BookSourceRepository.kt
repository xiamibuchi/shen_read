package io.shenread.core.contracts.repository

import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.flow.Flow

interface BookSourceRuleReader {
    suspend fun getSource(sourceUrl: String): BookSource?

    suspend fun getReadingSource(sourceUrl: String): BookSource? = getSource(sourceUrl)

    suspend fun resolveSource(candidate: BookSource, purpose: BookSourcePurpose): BookSource = candidate
}

interface BookSourceRepository : BookSourceRuleReader {

    /** 已启用书源的列表候选；执行规则前先调用 resolveSource。 */
    fun observeAll(): Flow<List<BookSource>>

    fun observeVisible(): Flow<List<BookSource>> = observeAll()

    /** 管理页用：包含已停用的源。 */
    fun observeAllIncludingDisabled(): Flow<List<BookSourceState>>

    /**
     * 导入书源 JSON。
     *
     * 支持三种形态（都是社区实际在用的）：
     * - 单个书源对象 `{ "bookSourceUrl": ... }`
     * - 书源数组 `[ {...}, {...} ]`
     * - 旧 App 导出的备份外壳 `{ "bookSources": [...] }`
     */
    suspend fun import(json: String): ImportResult

    suspend fun count(): Int

    /** 启用/停用。停用的源不参与搜索。 */
    suspend fun setEnabled(sourceUrl: String, enabled: Boolean)

    suspend fun delete(sourceUrl: String)

    /**
     * 导出全部书源为 JSON 数组。
     *
     * 优先吐 [BookSource.rawJson]（原始文本，字段零丢失）；
     * 没有 rawJson 的旧行则用结构化字段重建 —— 会丢字段，但聊胜于无。
     */
    suspend fun exportAll(): String

    suspend fun exportSelected(urls: Set<String>): String = error("不支持选中导出")

    suspend fun setEnabled(urls: Set<String>, enabled: Boolean) {
        urls.forEach { setEnabled(it, enabled) }
    }

    suspend fun delete(urls: Set<String>) {
        urls.forEach { delete(it) }
    }

    /** 完整替换单源规则；URL 必须保持一致，保留本地启停状态。 */
    suspend fun replace(sourceUrl: String, json: String): Unit = error("不支持编辑")

    suspend fun setGroup(urls: Set<String>, group: String): Unit = error("不支持分组")

    suspend fun changeGroups(urls: Set<String>, groups: String, remove: Boolean): Unit = error("不支持分组管理")
    suspend fun renameGroup(old: String, new: String): Unit = error("不支持分组管理")
    suspend fun setExploreEnabled(urls: Set<String>, enabled: Boolean): Unit = error("不支持发现开关")
    suspend fun moveToEdge(urls: Set<String>, toTop: Boolean): Unit = error("不支持手动排序")
    suspend fun moveBy(sourceUrl: String, delta: Int): Unit = error("不支持手动排序")
    suspend fun create(json: String): Unit = error("不支持新建书源")
}

/** 书源 + 启用状态（管理页需要展示停用的源）。 */
data class BookSourceState(
    val source: BookSource,
    val enabled: Boolean,
    val comment: String? = null,
    val removed: Boolean = false,
)

enum class BookSourcePurpose { SEARCH, EXPLORE, BOOK_INFO, FULL }

/** 导入结果。失败条目单独列出，不因为一条坏源整批失败。 */
data class ImportResult(val imported: Int, val skipped: Int, val failures: List<String>) {
    val isSuccess: Boolean get() = failures.isEmpty()
}
