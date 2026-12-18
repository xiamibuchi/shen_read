package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.FilterChip
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookSearchHit
import io.shenread.core.model.book.BookSearchQuery
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookSearchSheet(
    state: BookSearchUiState,
    currentChapterIndex: Int?,
    isLocal: Boolean,
    unit: String = "章",
    onQueryChange: (BookSearchQuery) -> Unit,
    onHit: (BookSearchHit) -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    downloadState: BookSearchDownloadState? = null,
    onDownload: (() -> Unit)? = null,
    onCancelDownload: (() -> Unit)? = null,
    onNextPage: (() -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val window = LocalWindowInfo.current
        val inputFocus = remember { FocusRequester() }
        val list = rememberLazyListState()
        val latestState by rememberUpdatedState(state)
        val nextPage by rememberUpdatedState(onNextPage)
        LaunchedEffect(Unit) {
            snapshotFlow { window.isWindowFocused }.first { it }
            withFrameNanos { }
            inputFocus.requestFocus()
            keyboard?.show()
        }
        LaunchedEffect(state.searchId, state.query.text, state.query.matchCase, state.query.chapterIndex) {
            list.scrollToItem(0)
            var requested: io.shenread.core.model.book.BookSearchCursor? = null
            snapshotFlow {
                val current = latestState
                current.result.nextCursor.takeIf {
                    !current.searching && !current.cancelled && current.result.finished &&
                        current.result.error == null && nextPage != null &&
                        list.layoutInfo.visibleItemsInfo.any { it.key == "search-footer" }
                }
            }.filterNotNull().collect { cursor ->
                if (cursor != requested) {
                    requested = cursor
                    nextPage?.invoke()
                }
            }
        }
        ReaderSystemBars(MaterialTheme.colorScheme.surface.toArgb())
        Surface(
            Modifier.fillMaxSize().testTag("book-search-screen"),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.safeDrawing,
                ).imePadding().padding(horizontal = 16.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BookSearchInput(state.query, onQueryChange, Modifier.weight(1f).focusRequester(inputFocus)) {
                        focus.clearFocus()
                        keyboard?.hide()
                        onQueryChange(state.query)
                    }
                    TextButton(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("关闭") }
                }
                BookSearchOptions(state.query, currentChapterIndex, unit, onQueryChange)
                io.shenread.core.designsystem.component.StableLinearProgress(state.searching)
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f).testTag("book-search-results"),
                    state = list,
                ) {
                    item(key = "search-status") {
                        BookSearchStatus(state, unit, onCancel) { onQueryChange(state.query) }
                    }
                    if (!isLocal && state.query.text.isNotBlank() && onDownload != null) {
                        item(key = "search-download") {
                            BookSearchDownloadControls(downloadState, unit, onDownload, onCancelDownload)
                        }
                    }
                    items(state.result.hits, key = { "hit:${it.id}" }, contentType = { "hit" }) { hit ->
                        BookSearchHitRow(hit) {
                            focus.clearFocus()
                            keyboard?.hide()
                            onHit(hit)
                        }
                    }
                    item(key = "search-footer") {
                        Box(
                            Modifier.fillMaxWidth().heightIn(min = 24.dp).testTag("book-search-footer"),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (state.searching && state.result.hits.isNotEmpty()) {
                                Text("正在搜索…", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookSearchDownloadControls(
    state: BookSearchDownloadState?,
    unit: String,
    start: () -> Unit,
    cancel: (() -> Unit)?,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "下载未缓存章节后搜索，会消耗流量。",
            style = MaterialTheme.typography.bodySmall,
        )
        state?.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (state != null && (state.running || state.total > 0)) {
            Text(
                "已下载 ${state.completed} / ${state.total} $unit，失败 ${state.failed} $unit",
                style = MaterialTheme.typography.labelSmall,
            )
        }
        io.shenread.core.designsystem.component.StableLinearProgress(state?.running == true)
        if (state?.running == true) {
            if (cancel != null) {
                TextButton(
                    onClick = cancel,
                    modifier = Modifier.testTag("book-search-stop-download"),
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text("停止联网搜索")
                }
            }
        } else {
            TextButton(
                onClick = start,
                modifier = Modifier.testTag("book-search-download"),
                contentPadding = PaddingValues(0.dp),
            ) {
                Text(if ((state?.failed ?: 0) > 0) "重试联网搜索" else "联网搜索全书")
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun BookSearchInput(
    query: BookSearchQuery,
    update: (BookSearchQuery) -> Unit,
    modifier: Modifier = Modifier,
    search: () -> Unit,
) {
    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    FilledTextField(
        value = query.text,
        onValueChange = { update(query.copy(text = boundedSearchText(it))) },
        hint = "关键词",
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }),
        modifier = modifier.focusRequester(inputFocus).testTag("book-search-query"),
        trailingIcon = if (query.text.isNotEmpty()) {
            {
                ShenIconButton(
                    onClick = {
                        update(query.copy(text = ""))
                        inputFocus.requestFocus()
                        keyboard?.show()
                    },
                    modifier = Modifier.testTag("book-search-clear"),
                ) {
                    ShenIcon(ShenIcon.CLOSE, description = "清空关键词", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            null
        },
    )
}

@Composable
private fun BookSearchOptions(
    query: BookSearchQuery,
    currentIndex: Int?,
    unit: String,
    update: (BookSearchQuery) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            compact = true,
            selected = query.chapterIndex == null,
            onClick = { update(query.copy(chapterIndex = null)) },
            label = { Text("全书") },
        )
        FilterChip(
            compact = true,
            selected = query.chapterIndex != null,
            enabled = currentIndex != null,
            onClick = { currentIndex?.let { update(query.copy(chapterIndex = it)) } },
            label = { Text("当前$unit") },
        )
        FilterChip(
            compact = true,
            selected = query.matchCase,
            onClick = { update(query.copy(matchCase = !query.matchCase)) },
            label = { Text("区分大小写") },
        )
    }
}

@Composable
private fun BookSearchStatus(state: BookSearchUiState, unit: String, cancel: () -> Unit, retry: () -> Unit) {
    val result = state.result
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.query.text.isBlank()) {
            Text("输入关键词搜索正文", style = MaterialTheme.typography.bodySmall)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    searchStatusLabel(state) + " · 已搜索 ${result.scannedChapters} / ${result.totalChapters} $unit",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (state.searching) {
                    TextButton(onClick = cancel) { Text("停止搜索") }
                } else {
                    TextButton(onClick = retry) { Text("重新搜索") }
                }
            }
            result.error?.let {
                Text("搜索未完成：$it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (result.finished && result.error == null && !state.cancelled &&
                result.searchableChapters == 0 && result.scannedChapters > 0
            ) {
                Text(
                    "未提取到可搜索文字",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (result.skippedChapters > 0) {
                Text(
                    "跳过 ${result.skippedChapters} $unit（未缓存或读取失败）",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun searchStatusLabel(state: BookSearchUiState): String = when {
    state.cancelled -> "已停止，找到 ${state.result.hits.size} 处"
    state.searching -> "搜索中，找到 ${state.result.hits.size} 处"
    state.result.hits.isNotEmpty() -> "找到 ${state.result.hits.size} 处"
    state.result.error != null -> "搜索失败，请重试"
    state.result.finished -> "未找到匹配内容"
    else -> "等待搜索"
}

@Composable
private fun BookSearchHitRow(hit: BookSearchHit, open: () -> Unit) {
    val matchStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
        fontWeight = FontWeight.Bold,
    )
    val snippet = buildAnnotatedString {
        append(hit.excerpt)
        val start = hit.matchStart.coerceIn(0, length)
        val end = hit.matchEnd.coerceIn(start, length)
        if (end > start) addStyle(matchStyle, start, end)
    }
    Column(
        Modifier.fillMaxWidth().testTag("book-search-hit:${hit.id}")
            .clickable(role = Role.Button, onClickLabel = "跳到搜索结果", onClick = open).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            snippet,
            style = MaterialTheme.typography.bodyMedium,
            minLines = 3,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider()
    }
}

private fun boundedSearchText(text: String): String {
    if (text.length <= BookSearchQuery.MAX_LENGTH) return text
    val end = if (Character.isHighSurrogate(text[BookSearchQuery.MAX_LENGTH - 1])) {
        BookSearchQuery.MAX_LENGTH - 1
    } else {
        BookSearchQuery.MAX_LENGTH
    }
    return text.substring(0, end)
}
