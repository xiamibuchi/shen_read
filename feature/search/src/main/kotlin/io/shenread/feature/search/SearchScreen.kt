package io.shenread.feature.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.ShenSearchField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.AggregatedSearchHit
import io.shenread.core.model.source.SearchHit
import io.shenread.core.model.source.SourceSearchResult
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover
import io.shenread.core.ui.component.EmptyContent
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.LoadingContent
import io.shenread.core.ui.component.ShenLazyColumn

/**
 * 搜索页。
 *
 * 与书架页一样保持极薄：只做「收集状态 → 渲染 → 转发意图」。
 * 多源搜索的逻辑在 `SearchBooksUseCase` 里，UI 不关心并发与容错。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onBack: (() -> Unit)? = null,
    onBook: (io.shenread.core.model.book.BookId) -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: SearchViewModel = hiltViewModel(),
    active: Boolean = true,
) {
    val onOpened by rememberUpdatedState(onBook.takeIf { active })
    LaunchedEffect(viewModel) { viewModel.opened.collect { onOpened?.invoke(it) } }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val keyword by viewModel.keyword.collectAsStateWithLifecycle()
    val added by viewModel.addedBooks.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = if (onBack == null) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
        topBar = {
            if (onBack != null) ShenPageTopBar("搜索", onBack)
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            SearchBar(
                keyword = keyword,
                onKeywordChanged = viewModel::onKeywordChanged,
                onSearch = viewModel::search,
            )

            SearchStateContent(uiState, added, viewModel::openDetails)
        }
    }
}

@Composable
internal fun SearchStateContent(state: SearchUiState, added: Set<String>, onOpen: (SearchHit) -> Unit) {
    var showFailures by remember { mutableStateOf(false) }
    val failures = when (state) {
        is SearchUiState.Empty -> state.failures
        is SearchUiState.Results -> state.failures
        else -> emptyList()
    }
    if (showFailures && failures.isNotEmpty()) {
        SearchFailureDialog(failures) { showFailures = false }
    }
    LaunchedEffect(failures.isEmpty()) {
        if (failures.isEmpty()) showFailures = false
    }
    when (state) {
        SearchUiState.Idle -> EmptyContent(message = "输入关键词跨书源搜索，或粘贴书籍网址识别")

        SearchUiState.NoSource -> EmptyContent(
            message = "还没有可用的书源\n先在「书源管理」里导入书源",
        )

        is SearchUiState.Searching -> {
            SearchProgress(state.completed, state.total, state.failed)
            LoadingContent()
        }

        is SearchUiState.Error -> ErrorContent(message = state.message)

        is SearchUiState.Empty -> {
            EmptySearchResult(state) { showFailures = true }
        }

        is SearchUiState.Results -> {
            SearchProgress(state.completedSources, state.totalSources, state.failedSources)
            if (state.isPartial && failures.isNotEmpty()) {
                TextButton(onClick = { showFailures = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("查看失败原因")
                }
            }
            HitList(
                hits = state.hits,
                added = added,
                onAdd = onOpen,
            )
        }
    }
}

private const val VISIBLE_SEARCH_FAILURES = 3

@Composable
private fun EmptySearchResult(state: SearchUiState.Empty, onShowFailures: () -> Unit) {
    if (state.failedSources == 0) {
        EmptyContent(message = "没有搜到这本书\n换个关键词或添加更多书源")
        return
    }
    val summary = if (state.failedSources == state.totalSources) {
        "${state.totalSources} 个书源均搜索失败，可在书源管理中检查连接"
    } else {
        "没有找到匹配结果；${state.failedSources}/${state.totalSources} 个书源搜索失败"
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        state.failures.take(VISIBLE_SEARCH_FAILURES).forEach { SearchFailure(it) }
        if (state.failures.size > VISIBLE_SEARCH_FAILURES) {
            TextButton(onClick = onShowFailures) { Text("查看全部失败原因") }
        }
    }
}

@Composable
private fun SearchFailureDialog(failures: List<SourceSearchResult>, dismiss: () -> Unit) {
    ShenDialog(
        onDismissRequest = dismiss,
        title = { Text("书源搜索失败") },
        text = {
            ShenLazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(failures, key = { it.sourceUrl }) { SearchFailure(it) }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("关闭") } },
    )
}

@Composable
private fun SearchFailure(source: SourceSearchResult) {
    Text(
        "${source.sourceName}：${source.error}",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
private fun SearchProgress(completed: Int, total: Int, failed: Int) {
    Text(
        text = when {
            total == 0 -> "正在读取书源…"
            completed < total -> "已搜索 $completed/$total 个书源 · $failed 个失败，结果会陆续显示"
            else -> "已完成 $completed/$total 个书源 · $failed 个失败"
        },
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SearchBar(keyword: String, onKeywordChanged: (String) -> Unit, onSearch: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ShenSearchField(
            value = keyword,
            onValueChange = onKeywordChanged,
            hint = "书名、作者或书籍网址",
            modifier = Modifier.weight(1f),
            keyboardActions = KeyboardActions(onSearch = {
                keyboard?.hide()
                onSearch()
            }),
        )
        TextButton(onClick = onSearch) { Text(if (keyword.startsWith("http", true)) "识别网址" else "搜索") }
    }
}

@Composable
private fun HitList(hits: List<AggregatedSearchHit>, added: Set<String>, onAdd: (SearchHit) -> Unit) {
    var choosing by remember { mutableStateOf<AggregatedSearchHit?>(null) }
    choosing?.let { group ->
        ShenDialog(
            onDismissRequest = { choosing = null },
            title = { Text("选择书源 · ${group.representative.result.name}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(group.sources, key = { it.sourceUrl + it.result.bookUrl }) { hit ->
                        TextButton(
                            onClick = {
                                onAdd(hit)
                                choosing = null
                            },

                        ) {
                            Text(hit.sourceName + if (hit.result.bookUrl in added) "（已在书架）" else " · 查看详情")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = null }) { Text("关闭") } },
        )
    }
    ShenLazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(items = hits, key = { it.key }) { group ->
            val hit = group.representative
            HitRow(
                hit = hit,
                sourceCount = group.sources.map { it.sourceUrl }.distinct().size,
                isAdded = group.sources.all { it.result.bookUrl in added },
                onAdd = { if (group.sources.size == 1) onAdd(hit) else choosing = group },
            )
        }
    }
}

@Composable
private fun HitRow(hit: SearchHit, sourceCount: Int, isAdded: Boolean, onAdd: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onAdd),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BookCover(
            name = hit.result.name,
            coverUrl = hit.result.coverUrl,
            sourceUrl = hit.sourceUrl,
            type = hit.type,
            modifier = Modifier.width(64.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = hit.result.name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = hit.result.author,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = hit.type.label + " · " +
                    if (sourceCount > 1) "共 $sourceCount 个书源" else hit.sourceName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = onAdd) {
                Text(
                    if (isAdded) {
                        "查看详情"
                    } else if (sourceCount > 1) {
                        "选择书源"
                    } else {
                        "查看详情"
                    },
                )
            }
        }
    }
}
