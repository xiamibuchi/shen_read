package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.OutlinedTextField
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookType
import io.shenread.core.model.source.SearchHit

@Composable
internal fun rememberChapterSourceAction(reader: ReaderViewModel, book: Book?): (() -> Unit)? {
    val viewModel: ReaderChapterSourceViewModel = hiltViewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.visible) {
        ChapterSourceSheet(
            state,
            viewModel::chooseSource,
            viewModel::chooseBook,
            viewModel::chooseChapter,
            viewModel::back,
            viewModel::dismiss,
            onConfirm = { viewModel.confirm(reader::changeChapterSource) },
            onClear = viewModel::requestClear,
        )
        if (state.clearTarget != null) {
            ShenDialog(
                onDismissRequest = viewModel::cancelClear,
                title = { Text("恢复本章默认来源？") },
                text = {
                    Column {
                        Text("将先载入默认正文，成功后恢复本章原书源；原阅读位置和书签会保留。")
                        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { viewModel.confirmClear(reader::changeChapterSource) },
                        enabled = !state.saving,
                    ) { Text(if (state.saving) "正在恢复…" else "确认恢复") }
                },
                dismissButton = {
                    TextButton(onClick = viewModel::cancelClear, enabled = !state.saving) { Text("取消") }
                },
            )
        }
    }
    return if (book != null && !book.isLocal && book.type == BookType.TEXT) {
        { reader.correctionSnapshot()?.first?.let { viewModel.open(book, it) } }
    } else {
        null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChapterSourceSheet(
    state: ChapterSourceUiState,
    onSource: (String) -> Unit,
    onBook: (SearchHit) -> Unit,
    onChapter: (Int) -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onClear: () -> Unit,
) {
    val saving by rememberUpdatedState(state.saving)
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !saving || it != SheetValue.Hidden },
    )
    io.shenread.core.designsystem.component.EdgeToEdgeSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(SHEET_HEIGHT).navigationBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                Modifier.weight(HEADER_WEIGHT, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("本章换源", style = MaterialTheme.typography.titleLarge)
                Text(state.anchor?.chapterTitle ?: "当前章节", style = MaterialTheme.typography.titleMedium)
                Text(
                    "只替换本章正文，请手动核对目标章节。目录和其他章节保留。",
                    style = MaterialTheme.typography.bodySmall,
                )
                ChapterSourceStatus(state, onClear)
                state.sourceName?.let { Text("目标书源：" + it, style = MaterialTheme.typography.bodySmall) }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            Column(Modifier.weight(CONTENT_WEIGHT), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.loading || state.saving) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShenCircularProgress()
                        Text(if (state.saving) "正在切换并核对阅读位置…" else "正在载入，可返回或取消")
                    }
                }
                if (!state.loading) ChapterSourceChoices(state, onSource, onBook, onChapter)
            }
            ChapterSourceFooter(state, onBack, onDismiss, onConfirm)
        }
    }
}

@Composable
private fun ChapterSourceFooter(
    state: ChapterSourceUiState,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = onDismiss, enabled = !state.saving, modifier = Modifier.weight(1f)) { Text("取消") }
        if (state.step != ChapterSourceStep.SOURCES) {
            TextButton(onClick = onBack, enabled = !state.saving, modifier = Modifier.weight(1f)) { Text("上一步") }
        }
        if (state.step == ChapterSourceStep.PREVIEW) {
            TextButton(
                onClick = onConfirm,
                enabled = state.preview != null && !state.loading && !state.saving,
                modifier = Modifier.weight(1f).testTag("chapter-source-confirm"),
            ) { Text("确认替换本章") }
        }
    }
}

@Composable
private fun ChapterSourceStatus(state: ChapterSourceUiState, onClear: () -> Unit) {
    val current = state.current ?: return
    Text(
        "当前记录：" + (state.currentSourceName ?: current.targetOrigin) + " · " + current.targetTitle,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    if (current.pending) Text("原记录章节：" + current.logicalTitle)
    state.currentIssue?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    TextButton(
        onClick = onClear,
        enabled = !state.saving,
        modifier = Modifier.testTag("chapter-source-clear"),
    ) { Text("恢复默认来源") }
    HorizontalDivider()
}

@Composable
private fun ChapterSourceChoices(
    state: ChapterSourceUiState,
    onSource: (String) -> Unit,
    onBook: (SearchHit) -> Unit,
    onChapter: (Int) -> Unit,
) {
    var filter by remember(state.step, state.directory) { mutableStateOf("") }
    if (state.step in setOf(ChapterSourceStep.SOURCES, ChapterSourceStep.CHAPTERS)) {
        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it.take(FILTER_LIMIT) },
            label = { Text(if (state.step == ChapterSourceStep.SOURCES) "筛选已启用文字书源" else "筛选目标章节") },
            modifier = Modifier.fillMaxWidth().testTag("chapter-source-filter"),
            singleLine = true,
            enabled = !state.saving,
        )
    }
    Box(Modifier.fillMaxSize()) {
        when (state.step) {
            ChapterSourceStep.SOURCES -> SourceChoices(state, filter, onSource)
            ChapterSourceStep.BOOKS -> BookChoices(state, onBook)
            ChapterSourceStep.CHAPTERS -> TargetChapterChoices(state, filter, onChapter)
            ChapterSourceStep.PREVIEW -> ChapterSourcePreviewText(state)
        }
    }
}

@Composable
private fun SourceChoices(state: ChapterSourceUiState, filter: String, onSource: (String) -> Unit) {
    val choices = state.sources.filter { it.name.contains(filter, ignoreCase = true) || it.url.contains(filter) }
    LazyColumn(Modifier.fillMaxSize()) {
        if (choices.isEmpty()) item { Text("没有可选书源，请先添加或启用其他文字书源。") }
        items(choices, key = { it.url }) { source ->
            SourceChoiceRow(source.name, source.url, !state.saving) { onSource(source.url) }
        }
    }
}

@Composable
private fun BookChoices(state: ChapterSourceUiState, onBook: (SearchHit) -> Unit) {
    LazyColumn(Modifier.fillMaxSize()) {
        item { Text("选择目标图书") }
        if (state.hits.isEmpty() && state.error == null) item { Text("未找到匹配图书，可返回选择其他书源或重试。") }
        items(state.hits, key = { it.sourceUrl + it.result.bookUrl }) { hit ->
            SourceChoiceRow(hit.result.name + " · " + hit.result.author, hit.result.bookUrl, !state.saving) {
                onBook(hit)
            }
        }
    }
}

@Composable
private fun TargetChapterChoices(state: ChapterSourceUiState, filter: String, onChapter: (Int) -> Unit) {
    val chapters = state.directory?.chapters ?: return
    val choices = remember(chapters, filter) {
        chapters.withIndex().filter { it.value.title.contains(filter, ignoreCase = true) }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Text("手动选择目标章节（共 " + chapters.size + " 章）") }
        if (choices.isEmpty()) item { Text("没有符合筛选条件的章节。") }
        items(choices, key = { it.index }) { (index, chapter) ->
            SourceChoiceRow((index + 1).toString() + ". " + chapter.title, null, !state.saving) { onChapter(index) }
        }
    }
}

@Composable
private fun ChapterSourcePreviewText(state: ChapterSourceUiState) {
    val preview = state.preview ?: return
    val target = preview.directory.chapters[preview.targetIndex]
    LazyColumn(Modifier.fillMaxSize().testTag("chapter-source-preview")) {
        item { Text("目标章节：" + target.title, style = MaterialTheme.typography.titleMedium) }
        item {
            Text(
                "完整正文 " + preview.body.length + " 字符；确认后替换当前章。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        item { Text(preview.body.take(PREVIEW_LIMIT)) }
        if (preview.body.length > PREVIEW_LIMIT) item { Text("预览仅展示前 12000 字符，确认后保存完整正文。") }
    }
}

@Composable
private fun SourceChoiceRow(title: String, detail: String?, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 12.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        detail?.let {
            Text(
                it,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    HorizontalDivider()
}

private const val PREVIEW_LIMIT = 12_000
private const val FILTER_LIMIT = 200
private const val SHEET_HEIGHT = 0.95f
private const val HEADER_WEIGHT = 0.35f
private const val CONTENT_WEIGHT = 0.65f
