package io.shenread.feature.source

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.contracts.repository.BookSourceState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class SourceSort(val label: String) {
    NAME("名称"),
    URL("网址"),
    UPDATED("更新时间"),
    RESPONSE("响应耗时"),
    WEIGHT("权重"),
    ENABLED("启用状态"),
    MANUAL("手动顺序"),
}

data class SourceListOptions(
    val filter: String = "全部",
    val group: String = "",
    val sort: SourceSort = SourceSort.NAME,
    val reverse: Boolean = false,
)

internal const val UNGROUPED_SOURCES = "\u0000"

@Singleton
class SourceListPreferences @Inject constructor(@ApplicationContext context: Context) {
    private val storage = context.getSharedPreferences("source_list_options", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        SourceListOptions(
            filter = storage.getString("filter", "全部").orEmpty(),
            group = storage.getString("group", "").orEmpty(),
            sort = SourceSort.entries.firstOrNull { it.name == storage.getString("sort", "NAME") } ?: SourceSort.NAME,
            reverse = storage.getBoolean("reverse", false),
        ),
    )
    val options = mutable.asStateFlow()

    fun save(options: SourceListOptions) {
        storage.edit().putString("filter", options.filter).putString("group", options.group)
            .putString("sort", options.sort.name).putBoolean("reverse", options.reverse).apply()
        mutable.value = options
    }
}

internal fun sourceGroups(item: BookSourceState): List<String> = sourceGroup(item)
    .split(Regex("[,，;；\\n]")).map(String::trim).filter(String::isNotBlank).distinct()

internal fun filterSourceList(
    sources: List<BookSourceState>,
    query: String,
    options: SourceListOptions,
    passed: Map<String, Boolean> = emptyMap(),
): List<BookSourceState> {
    val filtered = sources.filter { item ->
        val groups = sourceGroups(item)
        val groupMatches = options.group.isEmpty() ||
            (options.group == UNGROUPED_SOURCES && groups.isEmpty()) || options.group in groups
        matchesSourceState(item, options.filter, passed) && groupMatches &&
            listOf(item.source.name, item.source.url, sourceGroup(item))
                .any { it.contains(query.trim(), true) }
    }
    val comparator = when (options.sort) {
        SourceSort.NAME -> compareBy<BookSourceState> { it.source.name.lowercase() }
        SourceSort.URL -> compareBy<BookSourceState> { it.source.url.lowercase() }
        SourceSort.UPDATED -> compareByDescending<BookSourceState> { it.source.lastUpdateTime }
        SourceSort.RESPONSE -> compareBy<BookSourceState> { it.source.respondTime }
        SourceSort.WEIGHT -> compareByDescending<BookSourceState> { it.source.weight }
        SourceSort.ENABLED -> compareByDescending<BookSourceState> { it.enabled }
        SourceSort.MANUAL -> compareBy<BookSourceState> { it.source.customOrder }
    }.thenBy { it.source.name.lowercase() }.thenBy { it.source.url }
    return filtered.sortedWith(if (options.reverse) comparator.reversed() else comparator)
}

private fun matchesSourceState(item: BookSourceState, filter: String, passed: Map<String, Boolean>): Boolean = when {
    filter == "已移除" -> item.removed
    item.removed -> false
    else -> matchesActiveSourceState(item, filter, passed)
}

private fun matchesActiveSourceState(item: BookSourceState, filter: String, passed: Map<String, Boolean>): Boolean =
    when (filter) {
        "已启用" -> item.enabled
        "已停用" -> !item.enabled
        "需登录" -> !item.source.loginUrl.isNullOrBlank()
        "发现已启用" -> item.source.enabledExplore
        "发现已停用" -> !item.source.enabledExplore
        "检查失败" -> passed[item.source.url] == false
        "检查通过" -> passed[item.source.url] == true
        "未检查" -> item.source.url !in passed
        else -> true
    }

