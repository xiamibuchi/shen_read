package io.shenread.feature.reader

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.shenread.core.data.translation.ReadingTranslationChoice
import io.shenread.core.designsystem.component.FilterChip
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
@Suppress("TooGenericExceptionCaught", "LongMethod")
internal fun NovelTranslationReader(
    bookId: String,
    textSize: Float,
    open: suspend () -> NovelReadingPage,
    onDismiss: () -> Unit,
    model: NovelTranslationViewModel = hiltViewModel(),
) {
    var showSettings by rememberSaveable(bookId) { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(NovelDisplayMode.BILINGUAL) }
    var page by remember { mutableStateOf<NovelReadingPage?>(null) }
    var loader by remember { mutableStateOf<suspend () -> NovelReadingPage>(open) }
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var resume by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun close(restore: Boolean = true) {
        if (restore) resume?.invoke()
        onDismiss()
    }
    LaunchedEffect(request) {
        loading = true
        loadError = null
        try {
            val loaded = loader()
            resume = { loaded.resume(loaded.initialOffset) }
            page = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadError = "正文加载失败，请重试"
        } finally {
            loading = false
        }
    }
    val openSettings = LocalReaderTranslationService.current
    val choice = rememberReadingTranslationChoice(bookId)
    val configuration = rememberNovelTranslationConfiguration(model, mode, choice)
    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { close() }) { Text("返回阅读") }
                    Text(
                        page?.title ?: "翻译阅读",
                        Modifier.weight(1f).padding(horizontal = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(onClick = { showSettings = true }, enabled = choice != null) { Text("翻译设置") }
                }
                NovelModeBar(mode, choice, onSelect = { mode = it })
                if (loading) ShenLinearProgress(Modifier.fillMaxWidth())
                loadError?.let { message -> NovelTranslationIssue(message) { request++ } }
                configuration.error?.takeUnless { mode == NovelDisplayMode.ORIGINAL }?.let { message ->
                    NovelTranslationIssue(message, actionLabel = "设置") { showSettings = true }
                }
                page?.let { current ->
                    key(current) {
                        NovelParagraphList(
                            current,
                            mode,
                            textSize,
                            configuration.session,
                            loading || showSettings,
                        ) { offset ->
                            resume = { current.resume(offset) }
                        }
                    }
                } ?: Spacer(Modifier.weight(1f))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(enabled = page?.previous != null && !loading, onClick = {
                        page?.previous?.let {
                            loader = it
                            request++
                        }
                    }) { Text("上一节") }
                    TextButton(enabled = page?.next != null && !loading, onClick = {
                        page?.next?.let {
                            loader = it
                            request++
                        }
                    }) { Text("下一节") }
                }
            }
        }
    }
    if (showSettings && choice != null) {
        ReaderTranslationSettingsSheet(
            title = "翻译设置",
            bookId = bookId,
            initial = choice,
            onDismiss = { showSettings = false },
            onApply = { configuration.retry() },
            onServiceSettings = openSettings?.let { navigate ->
                {
                    close()
                    navigate()
                }
            },
        )
    }
}

private data class NovelTranslationConfiguration(
    val session: NovelTranslationSession?,
    val error: String?,
    val retry: () -> Unit,
)

@Composable
@Suppress("TooGenericExceptionCaught")
private fun rememberNovelTranslationConfiguration(
    model: NovelTranslationViewModel,
    mode: NovelDisplayMode,
    choice: ReadingTranslationChoice?,
): NovelTranslationConfiguration {
    var attempt by remember { mutableIntStateOf(0) }
    var session by remember(choice, attempt) { mutableStateOf<NovelTranslationSession?>(null) }
    var error by remember(choice, attempt) { mutableStateOf<String?>(null) }
    val translating = mode != NovelDisplayMode.ORIGINAL
    LaunchedEffect(translating, choice, attempt) {
        if (!translating || session != null || choice == null) return@LaunchedEffect
        error = null
        try {
            session = model.prepare(choice)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "翻译服务暂不可用"
        }
    }
    return NovelTranslationConfiguration(session, error) { attempt++ }
}

@Composable
private fun NovelModeBar(
    mode: NovelDisplayMode,
    choice: ReadingTranslationChoice?,
    onSelect: (NovelDisplayMode) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        choice?.let {
            Text(
                it.readerLabel(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NovelDisplayMode.entries.forEach { option ->
                FilterChip(selected = mode == option, onClick = { onSelect(option) }, label = { Text(option.label) })
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun NovelTranslationIssue(message: String, actionLabel: String = "重试", action: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(message, Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = action) { Text(actionLabel) }
    }
}

@Composable
private fun ColumnScope.NovelParagraphList(
    page: NovelReadingPage,
    mode: NovelDisplayMode,
    textSize: Float,
    session: NovelTranslationSession?,
    loading: Boolean,
    onPosition: (Int) -> Unit,
) {
    val initial = remember(page) { page.paragraphs.indexAt(page.initialOffset) }
    val list = rememberLazyListState(initial)
    val latestOnPosition by rememberUpdatedState(onPosition)
    LaunchedEffect(page, list) {
        var moved = false
        snapshotFlow { list.firstVisibleItemIndex }.collect { index ->
            moved = moved || index != initial
            if (moved) page.paragraphs.getOrNull(index)?.let { latestOnPosition(it.offset) }
        }
    }
    val translation = rememberNovelParagraphTranslations(page, mode, session, loading, list)
    if (mode != NovelDisplayMode.ORIGINAL && translation.failed) {
        NovelTranslationIssue("部分段落未译出，已保留原文", action = translation.retry)
    }
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (translation.running && mode != NovelDisplayMode.ORIGINAL) {
            ShenLinearProgress(Modifier.fillMaxWidth())
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        if (page.paragraphs.isEmpty()) {
            Text("本节没有可翻译的正文", Modifier.padding(24.dp))
        } else {
            LazyColumn(
                modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
                state = list,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(page.paragraphs, key = NovelParagraph::offset) { paragraph ->
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val lines = mode.visibleText(paragraph.text, translation.values[paragraph.offset])
                        lines.forEachIndexed { index, value ->
                            Text(
                                value,
                                color = if (lines.size > 1 && index == 0) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                fontSize = textSize.sp,
                                lineHeight = (textSize * 1.55f).sp,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class NovelParagraphTranslations(
    val values: Map<Int, String>,
    val failed: Boolean,
    val running: Boolean,
    val retry: () -> Unit,
)

@Composable
@Suppress("TooGenericExceptionCaught")
private fun rememberNovelParagraphTranslations(
    page: NovelReadingPage,
    mode: NovelDisplayMode,
    session: NovelTranslationSession?,
    loading: Boolean,
    list: LazyListState,
): NovelParagraphTranslations {
    val translations = remember(page, session) { mutableStateMapOf<Int, String>() }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    var translating by remember { mutableStateOf(false) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(page, session, mode == NovelDisplayMode.ORIGINAL, retry, loading, foreground) {
        if (session == null || mode == NovelDisplayMode.ORIGINAL || loading || !foreground) return@LaunchedEffect
        snapshotFlow {
            if (list.isScrollInProgress) emptyList() else list.layoutInfo.visibleItemsInfo.map { it.index }
        }.collectLatest { visible ->
            if (visible.isEmpty()) return@collectLatest
            val paragraphs = novelTranslationOrder(visible, page.paragraphs.size).map(page.paragraphs::get)
            val pending = paragraphs.filter { paragraph ->
                session.cached(paragraph)?.let { translations[paragraph.offset] = it }
                paragraph.offset !in translations
            }
            if (pending.isEmpty()) return@collectLatest
            delay(NOVEL_SETTLE_MS)
            translating = true
            try {
                session.translate(pending) { paragraph, value -> translations[paragraph.offset] = value }
                error = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally {
                translating = false
            }
        }
    }
    return NovelParagraphTranslations(translations, error, translating) {
        error = false
        retry++
    }
}

private const val NOVEL_SETTLE_MS = 280L
