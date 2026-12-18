package io.shenread.feature.bookinfo

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.MoreMenu
import io.shenread.core.designsystem.component.OutlinedButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.ui.component.EmptyContent
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.LoadingContent
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookInfoScreen(
    onBack: () -> Unit,
    onRead: (BookId) -> Unit,
    onSourceSwitched: (BookId) -> Unit,
    onDownloads: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: BookInfoViewModel = hiltViewModel(),
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val copy: (String) -> Unit = { value ->
        scope.launch {
            clipboard.setClipEntry(
                androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("书籍", value)),
            )
        }
    }
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val onShelf by viewModel.onShelf.collectAsStateWithLifecycle()
    val hasCustomButton by viewModel.hasCustomButton.collectAsStateWithLifecycle()
    val assetMessage by viewModel.assetMessage.collectAsStateWithLifecycle()
    val publicationDetails by viewModel.publicationDetails.collectAsStateWithLifecycle()
    val publicationError by viewModel.publicationError.collectAsStateWithLifecycle()

    // 换源成功由宿主返回原入口，书籍身份和标注保持不变。
    LaunchedEffect(Unit) {
        viewModel.switched.collect(onSourceSwitched)
    }
    val sourceState by viewModel.sourceState.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val downloadConcurrency by viewModel.downloadConcurrency.collectAsStateWithLifecycle()

    val detailTitle = (uiState as? BookInfoUiState.Success)?.book?.type?.let {
        if (it == io.shenread.core.model.book.BookType.VIDEO) "视频详情" else "书籍详情"
    } ?: "书籍详情"
    Scaffold(
        modifier = modifier,
        topBar = {
            BookInfoActionBar(
                detailTitle,
                onBack,
                onDownloads,
                (uiState as? BookInfoUiState.Success)?.book,
                viewModel,
                copy,
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (hasCustomButton) {
                Text(
                    "书源按钮",
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .combinedClickable(interactionSource = null, indication = null, onClick = {
                            viewModel.customButton()
                        }, onLongClick = { viewModel.customButton(true) })
                        .padding(16.dp),
                )
            }
            assetMessage?.let { Text(it, modifier = Modifier.padding(16.dp)) }
            when (val state = uiState) {
                BookInfoUiState.Loading -> LoadingContent()

                BookInfoUiState.Deleted -> EmptyContent(message = "这本书已从书架移除")

                is BookInfoUiState.Error -> ErrorContent(message = state.message)

                is BookInfoUiState.Success -> BookInfoContent(
                    book = state.book,
                    onSourceEvent = { event, value -> viewModel.sourceAction(event, value, copy) },
                    publicationDetails = publicationDetails,
                    publicationError = publicationError,
                    onRetryPublication = viewModel::loadPublicationDetails,
                    onReadClick = {
                        if (state.book.type == io.shenread.core.model.book.BookType.FILE) {
                            viewModel.downloadFile()
                        } else {
                            viewModel.onReadClicked(state.book.lastReadChapterTitle)
                            onRead(state.book.id)
                        }
                    },
                    onSwitchSource = viewModel::onFindAlternatives,
                    onDownload = viewModel::onDownload,
                    downloadProgress = downloadProgress,
                    downloadConcurrency = downloadConcurrency,
                    onConcurrencyChanged = viewModel::onConcurrencyChanged,
                    onShelf = onShelf,
                    onToggleShelf = viewModel::toggleShelf,
                    bookActions = {
                        viewModel.covers?.let { BookCoverActions(state.book, it) }
                        io.shenread.core.ui.component.BookExportActions(state.book.id, viewModel.exports)
                    },
                )
            }
        }
    }

    if (sourceState !is SourceSwitchState.Idle) {
        SourceSwitchSheet(
            state = sourceState,
            onChoose = viewModel::onSourceChosen,
            onDismiss = viewModel::onDismissSourceSheet,
            onRetry = viewModel::onRefreshAlternatives,
            currentSource = (uiState as? BookInfoUiState.Success)?.book?.origin.orEmpty(),
        )
    }
}

/**
 * 并发数选择。
 *
 * 范围对齐旧版阅读器 的线程数上限（1~32，其默认 32）：
 * 再高对手机带宽没有收益，只会更容易触发站点风控。
 */
private const val MIN_CONCURRENCY = 1

/** 上限对齐旧版阅读器 的默认线程数（32）。 */
private const val MAX_CONCURRENCY = 32

@Composable
private fun ConcurrencyDialog(initial: Int, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var value by remember { mutableIntStateOf(initial) }

    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("下载并发数") },
        text = {
            Column {
                io.shenread.core.ui.component.NumberSlider(
                    value = value.toFloat(),
                    onValueChange = { value = it.toInt() },
                    range = MIN_CONCURRENCY.toFloat()..MAX_CONCURRENCY.toFloat(),
                    step = 1f,
                    valueLabel = { "${it.toInt()} 路并发" },
                    lowerLabel = "串行",
                    upperLabel = "最多 32 路",
                )
                Text(
                    text = "并发越高越快，但更容易被站点限流；书源自带限速仍会生效。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(value) }) { Text("开始缓存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * 缓存进度行；没有任务时是一个按钮，点击先弹窗选并发数。
 *
 * 为什么放在这里而不是全局设置页：并发数只影响「缓存全书」，
 * 离使用场景最近的地方选最自然；选过的值会被记住。
 */
@Composable
internal fun DownloadRow(
    progress: DownloadProgress?,
    concurrency: Int,
    onConcurrencyChanged: (Int) -> Unit,
    onDownload: (Int) -> Unit,
) {
    val running = progress?.isRunning == true
    var picker by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth()) {
        if (progress != null) {
            val status = when {
                progress.isPaused -> "缓存已暂停，可在下载管理中继续"

                progress.isCancelled -> "缓存已取消"

                progress.isFailed -> "缓存失败，请重试"

                running -> "缓存中 ${progress.completed}/${progress.total}"

                else ->
                    "缓存完成 ${progress.completed}/${progress.total}" +
                        if (progress.failed > 0) "（失败 ${progress.failed} 章）" else ""
            }
            Text(text = status, style = MaterialTheme.typography.labelSmall)
            if (running) {
                ShenLinearProgress(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
        if (!running) {
            OutlinedButton(onClick = { picker = true }, modifier = Modifier.fillMaxWidth()) {
                Text(if (progress == null) "缓存全书（并发 $concurrency）" else "重新缓存（并发 $concurrency）")
            }
        }
    }
    if (picker) {
        ConcurrencyDialog(
            initial = concurrency,
            onDismiss = { picker = false },
            onConfirm = { value ->
                picker = false
                onConcurrencyChanged(value)
                onDownload(value)
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourceSwitchSheet(
    state: SourceSwitchState,
    onChoose: (io.shenread.core.model.source.SearchHit, io.shenread.core.model.book.SourceMigrationOptions) -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    currentSource: String,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selected by remember { mutableStateOf<io.shenread.core.model.source.SearchHit?>(null) }
    var showOptions by remember { mutableStateOf(false) }
    io.shenread.core.designsystem.component.EdgeToEdgeSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Text("换源", style = MaterialTheme.typography.titleMedium)
            Text("当前书源：$currentSource", maxLines = 2, overflow = TextOverflow.Ellipsis)
            when (state) {
                SourceSwitchState.Idle, SourceSwitchState.Loading -> LoadingContent()

                SourceSwitchState.Empty -> Text(
                    text = "其它书源里没找到这本书",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 16.dp),
                )

                is SourceSwitchState.Error -> Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 16.dp),
                )

                is SourceSwitchState.Ready -> LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(state.alternatives) { hit ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            TextButton(
                                onClick = {
                                    selected = hit
                                    showOptions = true
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = hit.sourceName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = hit.result.author,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = "目录地址：${hit.result.bookUrl}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (state != SourceSwitchState.Idle && state != SourceSwitchState.Loading) {
                TextButton(onClick = onRetry) { Text("重新搜索") }
            }
        }
    }
    io.shenread.core.ui.component.SourceMigrationOptionsSheet(
        show = showOptions,
        onDismiss = {
            showOptions = false
            selected = null
        },
        onConfirm = { options ->
            selected?.let { onChoose(it, options) }
            showOptions = false
            selected = null
        },
    )
}

@Preview
@Composable
private fun BookInfoPreview() {
    ShenReadTheme {
        BookInfoContent(
            book = Book(
                id = BookId("preview"),
                name = "剑来",
                author = "烽火戏诸侯",
                origin = "loc_book",
                coverUrl = null,
                intro = "大千世界，无奇不有。",
                groupId = 0,
                totalChapterCount = 1024,
                lastReadChapterTitle = "第一章 惊蛰",
                lastReadAt = null,
                updatedAt = 0,
            ),
            onReadClick = {},
            onSwitchSource = {},
            onDownload = {},
            downloadProgress = null,
            downloadConcurrency = 16,
            onConcurrencyChanged = {},
        )
    }
}

internal fun Book.readActionLabel(): String = when (type) {
    io.shenread.core.model.book.BookType.AUDIO, io.shenread.core.model.book.BookType.VIDEO -> "播放"

    io.shenread.core.model.book.BookType.IMAGE -> when (origin) {
        "loc_book:pdf" -> "阅读 PDF"
        "loc_book:azw4" -> "阅读 AZW4"
        else -> "查看漫画"
    }

    io.shenread.core.model.book.BookType.FILE -> "下载文件"

    else -> if (lastReadChapterTitle == null) "开始阅读" else "继续阅读"
}
