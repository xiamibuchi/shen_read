package io.shenread.feature.reader

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.Bookmark
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.isNightReading
import io.shenread.core.model.settings.readerColumns
import io.shenread.core.model.settings.resolvedBackground
import io.shenread.core.ui.component.LoadingContent
import io.shenread.core.ui.component.LocalReadingPositionCapture
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.core.ui.component.ReadingPositionCapture
import io.shenread.core.ui.component.ReadingViewportCapture
import io.shenread.core.ui.component.StatusPage
import io.shenread.core.ui.component.rememberReadingPresentation
import io.shenread.feature.reader.page.HighlightOverlay
import io.shenread.feature.reader.page.PaginatedTextView
import io.shenread.feature.reader.page.ReaderStyle

/**
 * 阅读器界面。
 *
 * 结构上刻意做得极薄：Compose 只负责「把状态喂给自绘控件 + 转发控件回调」。
 * 分页、绘制、触摸全部在 [PaginatedTextView] 内完成 ——
 * 这样阅读器不会重蹈旧项目 3510 行 Activity 的覆辙。
 */
@Composable
fun ReaderScreen(
    onOpenReplaceRules: () -> Unit,
    modifier: Modifier = Modifier,
    entry: ReaderEntryViewModel = hiltViewModel(),
    onBookInfo: (BookId) -> Unit = {},
    onSwitchSource: (BookId) -> Unit = {},
    onBack: () -> Unit = {},
    onDownloads: () -> Unit = {},
) {
    val book by entry.book.collectAsStateWithLifecycle()
    val onShelf by entry.onShelf.collectAsStateWithLifecycle()
    val changingShelf by entry.changingShelf.collectAsStateWithLifecycle()
    val sourceButton by entry.hasCustomButton.collectAsStateWithLifecycle()
    val shelfError by entry.shelfError.collectAsStateWithLifecycle()
    shelfError?.let { error ->
        ShenDialog(
            onDismissRequest = { entry.shelfError.value = null },
            title = { Text("书架操作失败") },
            text = { Text(error) },
            confirmButton = { TextButton(onClick = { entry.shelfError.value = null }) { Text("知道了") } },
        )
    }
    val routedBook = book
    val pageTurns = remember(entry) { entry.pageTurnControls() }
    DisposableEffect(entry) { onDispose { entry.ready() } }
    if (routedBook == null) {
        ReaderLoadingPage(onBack, modifier)
        return
    }
    CompositionLocalProvider(
        LocalReaderReady provides entry::ready,
        LocalReaderSourceEvent provides entry::sourceEvent,
        LocalReaderSourceAction provides if (sourceButton) {
            ReaderSourceAction({ entry.customButton() }, { entry.customButton(true) })
        } else {
            null
        },
        LocalReaderShelfAction provides ReaderShelfAction(onShelf, changingShelf, entry::toggleShelf),
        LocalReaderPageTurn provides pageTurns,
    ) {
        if (routedBook.origin in setOf("loc_book:epub", "loc_book:mobi")) {
            val epub: EpubReaderViewModel = hiltViewModel()
            val settings by epub.settings.collectAsStateWithLifecycle()
            val resolved by epub.settingsResolved.collectAsStateWithLifecycle()
            ReaderLanProgress(routedBook.id, epub::flush, {}, epub::applySyncedProgress) {
                ReaderFrame(settings, resolved, epub::flush, onBack, modifier) {
                    EpubReaderScreen(
                        book = routedBook,
                        initialSettings = settings,
                        onBookInfo = { onBookInfo(routedBook.id) },
                        viewModel = epub,
                    )
                    ReaderProgressSyncNotice({}, epub::applySyncedProgress, Modifier.align(Alignment.TopCenter))
                }
            }
        } else {
            val reader: ReaderViewModel = hiltViewModel()
            val settings by reader.settings.collectAsStateWithLifecycle()
            val resolved by reader.settingsResolved.collectAsStateWithLifecycle()
            val context = LocalContext.current
            val capture = remember(reader) { ReadingPositionCapture() }
            val flush: () -> Unit = {
                capture.capture()
                reader.flushPosition()
            }
            ReaderLanProgress(
                routedBook.id,
                flush,
                { io.shenread.feature.reader.aloud.ReadAloudService.stop(context) },
                reader::applySyncedProgress,
            ) {
                ReaderFrame(
                    settings,
                    resolved,
                    flush,
                    onBack,
                    modifier,
                    media = routedBook.type in setOf(BookType.AUDIO, BookType.VIDEO),
                ) {
                    CompositionLocalProvider(LocalReadingPositionCapture provides capture) {
                        StandardReaderScreen(
                            onOpenReplaceRules,
                            Modifier,
                            reader,
                            onBookInfo,
                            onSwitchSource,
                            onDownloads,
                        )
                    }
                    ReaderProgressSyncNotice(
                        { io.shenread.feature.reader.aloud.ReadAloudService.stop(context) },
                        reader::applySyncedProgress,
                        Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderFrame(
    settings: ReaderSettings,
    resolved: Boolean,
    flush: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
    media: Boolean = false,
    content: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit,
) {
    if (!resolved && !media) {
        Box(
            modifier.fillMaxSize().background(
                androidx.compose.ui.graphics.Color(settings.resolvedBackground().backgroundArgb),
            ),
        ) {
            ReaderLoadingPage(onBack)
        }
        return
    }
    val latestFlush by rememberUpdatedState(flush)
    val chrome = remember(onBack) {
        ReaderChromeState {
            latestFlush()
            onBack()
        }
    }
    PageBackHandler(chrome::requestBack)
    ReaderSystemBars(
        if (media) MaterialTheme.colorScheme.surface.toArgb() else settings.resolvedBackground().backgroundArgb,
        showStatusBar = chrome.visible,
    )
    CompositionLocalProvider(
        LocalReaderChrome provides chrome,
        LocalReaderInsets provides readerContentInsets(),
        io.shenread.core.designsystem.component.LocalImmersiveSheets provides true,
        LocalReaderOrientation provides rememberReaderOrientation(flush),
    ) {
        if (media) {
            androidx.compose.material3.Surface(modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize(), content = content)
            }
        } else {
            io.shenread.core.designsystem.theme.ShenReadTheme(darkTheme = settings.isNightReading()) {
                ReaderReadingEnvironment(settings) {
                    Box(
                        modifier.fillMaxSize().background(
                            androidx.compose.ui.graphics.Color(settings.resolvedBackground().backgroundArgb),
                        ),
                        content = content,
                    )
                }
            }
        }
    }
}

@Composable
private fun StandardReaderScreen(
    onOpenReplaceRules: () -> Unit,
    modifier: Modifier,
    viewModel: ReaderViewModel,
    onBookInfo: (BookId) -> Unit,
    onSwitchSource: (BookId) -> Unit,
    onDownloads: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    StandardReaderReady(uiState)
    FlushReaderPosition(viewModel)
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val isLocal by viewModel.isLocal.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val readAloud by viewModel.readAloudState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    ReadAloudErrorEffect(error = readAloud.error, hostState = snackbarHostState)
    ReaderMessageEffect(message, snackbarHostState, viewModel::clearMessage)
    val appearance = rememberReaderRendering(settings)
    // Keep the paper and open settings mounted while the next font/background is resolved.
    var lastReadyAppearance by remember { mutableStateOf<ReaderRenderingAppearance?>(null) }
    SideEffect { if (appearance.ready) lastReadyAppearance = appearance }
    val displayedAppearance = appearance.takeIf { it.ready } ?: lastReadyAppearance
    var showToc by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(viewModel.openTocOnStart) }
    var showSettings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showReadAloud by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showBookMenu by remember { mutableStateOf(false) }
    var showListeningMenu by remember { mutableStateOf(false) }
    var novelStart by remember { mutableStateOf<Pair<ChapterContent, Int>?>(null) }
    val book by viewModel.book.collectAsStateWithLifecycle()
    val localText = isLocal && book?.type == io.shenread.core.model.book.BookType.TEXT
    ReaderSettingsFrame(
        open = showSettings,
        reader = {
            StandardReaderViewport(
                viewModel,
                uiState,
                displayedAppearance,
                localText,
                onOpenReplaceRules,
                snackbarHostState,
                modifier,
                StandardViewportActions(
                    { showToc = true },
                    { showSettings = true },
                    { showListeningMenu = true },
                    { showBookMenu = true },
                    book?.takeUnless { it.isLocal }?.let { sourceBook ->
                        {
                            viewModel.flushPosition()
                            onSwitchSource(sourceBook.id)
                        }
                    },
                ),
            )
        },
        settings = { pane, bottomWidth ->
            ReaderSettingsDialog(viewModel, settings, uiState, pane, bottomWidth) { showSettings = false }
        },
    )

    StandardReaderPageTurns(
        settings,
        uiState,
        readAloud,
        paused = showToc || showSettings || showReadAloud || showBookMenu || showListeningMenu ||
            novelStart != null,
        snackbarHostState,
        viewModel::updateAutoTurnInterval,
    )

    ReaderListeningMenu(
        visible = showListeningMenu,
        intervalSeconds = settings.autoTurnIntervalSeconds,
        onListen = { showReadAloud = true },
        onDismiss = { showListeningMenu = false },
    )

    StandardReaderTocPanel(viewModel, book, bookmarks, localText, chapters, uiState, showToc) { showToc = false }
    StandardReaderOverlays(viewModel, localText)
    if ((uiState as? ReaderUiState.Reading)?.document?.body is ChapterBody.Text) {
        StandardReadAloudHost(
            viewModel,
            book,
            bookmarks,
            showReadAloud,
            { showReadAloud = true },
            { showReadAloud = false },
            { showToc = true },
        )
    }
    StandardReaderMenu(
        viewModel, book, uiState, showBookMenu, { showBookMenu = false },
        onBookInfo, onSwitchSource, onDownloads, { showSettings = true },
        onOpenReplaceRules = onOpenReplaceRules,
        onTranslateNovel = {
            val reading = uiState as? ReaderUiState.Reading
            reading?.document?.let { novelStart = it to viewModel.resumeDisplayOffset(reading) }
        },
    )
    novelStart?.let { (content, offset) ->
        NovelTranslationReader(
            viewModel.bookId.value,
            settings.textSizeSp,
            open = { viewModel.novelReadingPage(content, offset) },
            onDismiss = { novelStart = null },
        )
    }
}

@Composable
private fun StandardReaderMenu(
    viewModel: ReaderViewModel,
    book: io.shenread.core.model.book.Book?,
    uiState: ReaderUiState,
    visible: Boolean,
    onDismiss: () -> Unit,
    onBookInfo: (BookId) -> Unit,
    onSwitchSource: (BookId) -> Unit,
    onDownloads: () -> Unit,
    onAppearance: () -> Unit,
    onOpenReplaceRules: () -> Unit,
    onTranslateNovel: () -> Unit,
) {
    val body = (uiState as? ReaderUiState.Reading)?.document?.body
    val media = body as? ChapterBody.Media
    if (media != null) {
        MediaReaderMenu(
            body = media,
            book = book,
            visible = visible,
            onDismiss = onDismiss,
            onInfo = {
                viewModel.flushPosition()
                onBookInfo(BookId(viewModel.readingBookId))
            },
            onSwitchSource = {
                viewModel.flushPosition()
                onSwitchSource(BookId(viewModel.readingBookId))
            },
            onRefresh = viewModel::refreshDirectory,
            onDownloads = {
                viewModel.flushPosition()
                onDownloads()
            },
            onDownload = { quality -> viewModel.downloadAsset(media.url, quality) },
            onBookmark = { viewModel.addBookmark() },
        )
    } else {
        StandardBookMenu(
            viewModel,
            book,
            visible,
            onDismiss,
            onBookInfo,
            onSwitchSource,
            onAppearance = onAppearance.takeIf { body is ChapterBody.Pdf || body is ChapterBody.Images },
            onTranslateNovel = onTranslateNovel.takeIf { body is ChapterBody.Text },
            onOpenReplaceRules = onOpenReplaceRules.takeIf { body is ChapterBody.Text },
        )
    }
}

@Composable
private fun StandardReaderReady(uiState: ReaderUiState) {
    val ready = LocalReaderReady.current
    LaunchedEffect(uiState) {
        if (uiState is ReaderUiState.Error ||
            (uiState as? ReaderUiState.Reading)?.document?.body?.let { it !is ChapterBody.Text } == true
        ) {
            ready()
        }
    }
}

private class StandardViewportActions(
    val onToc: () -> Unit,
    val onSettings: () -> Unit,
    val onReadAloud: () -> Unit,
    val onMore: () -> Unit,
    val onSwitchSource: (() -> Unit)?,
)

@Composable
private fun StandardReaderOverlays(viewModel: ReaderViewModel, localText: Boolean) {
    ReaderImportDialogs(viewModel)
    ReaderBookSearchPanel(viewModel, localText)
    ReadingRestorePrompt(viewModel)
}

@Composable
private fun StandardReaderPageTurns(
    settings: ReaderSettings,
    uiState: ReaderUiState,
    readAloud: io.shenread.feature.reader.aloud.ReadAloudState,
    paused: Boolean,
    snackbar: androidx.compose.material3.SnackbarHostState,
    onIntervalChange: (Int) -> Unit,
) {
    val reading = uiState as? ReaderUiState.Reading
    val speechPlaying = readAloud.isPlaying && readAloud.bookId == reading?.chapter?.bookId?.value
    val mediaChapter = reading?.document?.body is ChapterBody.Media
    val pageTurns = LocalReaderPageTurn.current
    ReaderAutoTurnLayer(
        pageTurns,
        settings,
        paused || speechPlaying,
        onIntervalChange = onIntervalChange,
    ) { snackbar.showSnackbar(it) }
    ReaderVolumeKeyPageTurn(pageTurns, settings.volumeKeyPageTurn, blocked = speechPlaying || mediaChapter)
}

@Composable
private fun StandardReaderViewport(
    viewModel: ReaderViewModel,
    uiState: ReaderUiState,
    appearance: ReaderRenderingAppearance?,
    localText: Boolean,
    onOpenReplaceRules: () -> Unit,
    snackbarHostState: androidx.compose.material3.SnackbarHostState,
    modifier: Modifier,
    actions: StandardViewportActions,
) {
    if (appearance == null) {
        ReaderLoadingPage(LocalReaderChrome.current::requestBack, modifier)
    } else {
        ReaderViewport(
            viewModel, uiState, appearance.style, appearance.background, localText, onOpenReplaceRules,
            snackbarHostState, actions, modifier,
        )
    }
}

@Composable
private fun StandardReaderTocPanel(
    viewModel: ReaderViewModel,
    book: io.shenread.core.model.book.Book?,
    bookmarks: List<Bookmark>,
    localText: Boolean,
    chapters: List<BookChapter>,
    uiState: ReaderUiState,
    open: Boolean,
    onDismiss: () -> Unit,
) {
    if (!open) return
    StandardReaderToc(
        viewModel,
        book,
        bookmarks,
        localText,
        chapters,
        uiState,
        { index ->
            viewModel.onJumpToChapter(index)
            onDismiss()
        },
        onDismiss,
    )
}

@Composable
private fun StandardReaderToc(
    viewModel: ReaderViewModel,
    book: io.shenread.core.model.book.Book?,
    bookmarks: List<Bookmark>,
    localText: Boolean,
    chapters: List<BookChapter>,
    uiState: ReaderUiState,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val currentIndex = (uiState as? ReaderUiState.Reading)?.chapter?.index ?: 0
    val media = (uiState as? ReaderUiState.Reading)?.document?.body as? ChapterBody.Media
    if (media?.video == true) {
        VideoTocSheet(book, chapters, currentIndex, onJump, onDismiss)
    } else {
        TocSheet(
            reader = viewModel,
            book = book,
            bookmarks = bookmarks,
            showProgress = localText,
            chapters = chapters,
            currentIndex = currentIndex,
            onJump = onJump,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun VideoTocSheet(
    book: io.shenread.core.model.book.Book?,
    chapters: List<BookChapter>,
    currentIndex: Int,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var reversed by rememberSaveable { mutableStateOf(false) }
    val filtered = remember(chapters, query, reversed) { orderedDirectory(chapters, query, reversed) }
    val selected = remember(filtered, currentIndex) { filtered.indexOfFirst { it.index == currentIndex } }
    val listState = rememberReaderDirectoryListState(selected, filtered.size, query, reversed)
    ReaderTocDrawer(onDismiss) {
        book?.let {
            Text(
                it.name,
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        ReaderDirectoryToolbar(query, { query = it }, reversed, { reversed = it }, "video-episode-search")
        if (filtered.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { Text("没有匹配的选集") }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("video-episode-list"),
                overscrollEffect = null,
            ) {
                itemsIndexed(filtered, key = { _, chapter -> chapter.index }) { _, chapter ->
                    SourceChapterDirectoryRow(chapter, chapter.index == currentIndex) {
                        onJump(chapter.index)
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
private fun StandardReadAloudHost(
    viewModel: ReaderViewModel,
    book: io.shenread.core.model.book.Book?,
    bookmarks: List<Bookmark>,
    visible: Boolean,
    onShow: () -> Unit,
    onDismiss: () -> Unit,
    onToc: () -> Unit,
) {
    io.shenread.feature.reader.aloud.ReadAloudHost(
        viewModel.readingBookId, book, visible,
        onShow, onDismiss, viewModel::toggleReadAloud, { viewModel.addBookmark() },
        onToc, bookmarks, viewModel::removeBookmark, viewModel::updateBookmarkNote,
        readingPosition = viewModel.currentBookmarkLocator(), onJumpBookmark = viewModel::onJumpToBookmark,
    )
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun StandardBookMenu(
    viewModel: ReaderViewModel,
    book: io.shenread.core.model.book.Book?,
    visible: Boolean,
    onDismiss: () -> Unit,
    onBookInfo: (BookId) -> Unit,
    onSwitchSource: (BookId) -> Unit,
    onAppearance: (() -> Unit)? = null,
    onTranslateNovel: (() -> Unit)? = null,
    onOpenReplaceRules: (() -> Unit)? = null,
) {
    var showTextTools by remember { mutableStateOf(false) }
    val localPages = book?.isLocal == true && book.type == io.shenread.core.model.book.BookType.IMAGE
    val localText = book?.origin == "loc_book"
    val exportOriginal = rememberPageOriginalExport(book?.name, book?.origin, viewModel)
    val exportCorrected = rememberCorrectedExport(false, book?.name ?: "图书", viewModel::exportCorrected)
    val exportBook = io.shenread.core.ui.component.rememberBookExport(
        BookId(viewModel.readingBookId),
        viewModel.exports,
        includeBackups = false,
        correctedExport = exportCorrected.takeIf { localText },
    )
    val backup = io.shenread.core.ui.component.rememberBookExport(
        BookId(viewModel.readingBookId),
        viewModel.exports,
        backupOnly = true,
    )
    val chapterSource = rememberChapterSourceAction(viewModel, book)
    CorrectionEditor(viewModel.correction)
    val chrome = LocalReaderChrome.current
    val tools: @Composable () -> Unit = {
        ReaderBookMenu(
            book = book,
            onDismiss = {
                chrome.visible = false
                onDismiss()
            },
            onInfo = {
                viewModel.flushPosition()
                onBookInfo(BookId(viewModel.readingBookId))
            },
            onSwitchSource = {
                viewModel.flushPosition()
                onSwitchSource(BookId(viewModel.readingBookId))
            },
            onRefresh = viewModel::refreshDirectory,
            onExportOriginal = exportOriginal.takeIf { localPages },
            onChapterSource = chapterSource,
            onAppearance = onAppearance,
            onExport = exportBook, onBackup = backup,
            onTranslateNovel = onTranslateNovel,
            onTextTools = onOpenReplaceRules?.let { { showTextTools = true } },
            onEditChapter = viewModel::editChapter.takeIf { localText },
        )
    }
    ReaderMoreContent(tools)
    if (visible) io.shenread.core.designsystem.component.EdgeToEdgeSheet(onDismissRequest = onDismiss) { tools() }
    if (showTextTools && onOpenReplaceRules != null) {
        val dismiss = { showTextTools = false }
        io.shenread.core.designsystem.component.EdgeToEdgeSheet(onDismissRequest = dismiss) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                ReaderTextFileActions(viewModel, localText, dismiss, onOpenReplaceRules)
            }
        }
    }
}

@Composable
private fun ReaderViewport(
    viewModel: ReaderViewModel,
    uiState: ReaderUiState,
    readerStyle: ReaderStyle,
    background: Painter,
    isLocal: Boolean,
    onOpenReplaceRules: () -> Unit,
    snackbarHostState: androidx.compose.material3.SnackbarHostState,
    actions: StandardViewportActions,
    modifier: Modifier,
) {
    val loading by viewModel.isLoading.collectAsStateWithLifecycle()
    val chapterJump by viewModel.chapterJump.collectAsStateWithLifecycle()
    val highlights by viewModel.highlights.collectAsStateWithLifecycle()
    val readAloud by viewModel.readAloudState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val book by viewModel.book.collectAsStateWithLifecycle()
    val toggleDayNight = rememberReaderDayNightAction()
    val chrome = LocalReaderChrome.current
    val media = (uiState as? ReaderUiState.Reading)?.document?.body is ChapterBody.Media
    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (media) {
                    Modifier.background(MaterialTheme.colorScheme.surface)
                } else {
                    Modifier.drawBehind { with(background) { draw(size) } }
                },
            ),
    ) {
        when (val state = uiState) {
            ReaderUiState.Loading -> ReaderLoadingPage(chrome::requestBack)

            is ReaderUiState.Error -> ReaderError(
                state,
                chrome::requestBack,
                viewModel::onRetry,
                actions.onSwitchSource,
                onOpenReplaceRules.takeUnless { isLocal },
            )

            is ReaderUiState.Reading -> if (state.document?.body != null &&
                state.document.body !is io.shenread.core.model.book.ChapterBody.Text
            ) {
                val comic = state.document.body is ChapterBody.Images
                if (comic) {
                    val preview by viewModel.comicPages.preview.collectAsStateWithLifecycle()
                    Box(
                        Modifier.fillMaxSize().readerChromeTap(preview == null) { chrome.visible = !chrome.visible },
                    ) {
                        BodyReaderContent(state.document, viewModel, onOpenToc = actions.onToc, onMore = actions.onMore)
                    }
                } else {
                    BodyReaderContent(state.document, viewModel, onOpenToc = actions.onToc, onMore = actions.onMore)
                }
            } else {
                ReadingContent(
                    reading = state,
                    background = background,
                    highlights = highlights,
                    style = readerStyle,
                    viewModel = viewModel,
                    onOpenToc = actions.onToc,
                    onOpenSettings = actions.onSettings,
                    isReadingAloud = readAloud.isPlaying && readAloud.bookId == state.chapter.bookId.value,
                    onToggleReadAloud = actions.onReadAloud,
                    onMore = actions.onMore,
                )
            }
        }
        val comicState = (uiState as? ReaderUiState.Reading)?.takeIf {
            it.document?.body is ChapterBody.Images
        }
        if (comicState != null) {
            ReaderComicChrome(
                book?.name.orEmpty(), comicState, viewModel, actions.onToc, actions.onSettings, actions.onMore,
                androidx.compose.ui.graphics.Color(readerStyle.textColorArgb), toggleDayNight,
                settings.isNightReading(), background,
            )
        }
        if (uiState is ReaderUiState.Reading) {
            ReaderJumpNotice(chapterJump, loading, viewModel::retryChapterJump, Modifier.align(Alignment.TopCenter))
        }
        // 最后绘制提示，避免原生正文控件和底部工具栏遮挡。
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 108.dp),
        )
        if (uiState is ReaderUiState.Error) {
            TextButton(
                onClick = actions.onMore,
                modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding(),
            ) {
                Text("图书操作")
            }
        }
    }
}

@Composable
private fun ReaderJumpNotice(jump: ChapterJumpStatus?, loading: Boolean, onRetry: () -> Unit, modifier: Modifier) {
    val notice = modifier.padding(horizontal = 16.dp, vertical = READING_HEADER_HEIGHT)
    when (jump) {
        is ChapterJumpStatus.Loading -> ReaderLoadNotice(
            "正在打开 ${jump.title.ifBlank { "目标章节" }}…",
            notice,
        )

        is ChapterJumpStatus.Failed -> ReaderLoadNotice(
            "${jump.title.ifBlank { "目标章节" }} · ${jump.message}",
            notice.testTag("reader-jump-retry"),
            retry = onRetry,
        )

        null -> if (loading) ShenLinearProgress(modifier.fillMaxWidth())
    }
}

@Composable
private fun ReaderMessageEffect(
    message: String?,
    host: androidx.compose.material3.SnackbarHostState,
    clear: () -> Unit,
) {
    LaunchedEffect(message) {
        message?.let {
            host.showSnackbar(it)
            clear()
        }
    }
}

@Composable
private fun FlushReaderPosition(viewModel: ReaderViewModel) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val capture = LocalReadingPositionCapture.current
    DisposableEffect(lifecycle, viewModel, capture) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    viewModel.setReaderActive(true)
                    viewModel.resumeReadingSession()
                }

                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                    capture?.capture()
                    viewModel.flushPosition()
                    viewModel.setReaderActive(false)
                    viewModel.pauseReadingSession()
                }

                androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                    viewModel.setReaderActive(false)
                    viewModel.flushPosition()
                }

                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            capture?.capture()
            viewModel.setReaderActive(false)
            viewModel.pauseReadingSession()
            viewModel.flushPosition()
        }
    }
}

@Composable
internal fun ReaderLoadingPage(onBack: () -> Unit, modifier: Modifier = Modifier) {
    StatusPage("正在加载", onBack, modifier) { LoadingContent() }
}

@Composable
private fun ReaderError(
    state: ReaderUiState.Error,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onSwitchSource: (() -> Unit)?,
    onOpenReplaceRules: (() -> Unit)?,
) {
    StatusPage("阅读失败", onBack, onRefresh = onRetry.takeIf { state.canRetry }) {
        Column(Modifier.fillMaxSize()) {
            ReaderErrorMessage(state, onRetry, onSwitchSource, Modifier.weight(1f))
            if (onOpenReplaceRules != null) TextButton(onClick = onOpenReplaceRules) { Text("管理替换规则") }
        }
    }
}

@Composable
private fun ReaderErrorMessage(
    state: ReaderUiState.Error,
    onRetry: () -> Unit,
    onSwitchSource: (() -> Unit)?,
    modifier: Modifier,
) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                state.message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.canRetry) Button(onClick = onRetry) { Text("重试") }
                if (onSwitchSource != null) TextButton(onClick = onSwitchSource) { Text("换源") }
            }
        }
    }
}

/**
 * 朗读失败提示（最常见原因：系统没装 TTS 引擎）。
 *
 * 抽成独立 composable：主函数已接近 detekt 的方法长度上限，
 * 而且这段逻辑与渲染无关，放在一起只会干扰阅读。
 */
@Composable
private fun ReadAloudErrorEffect(error: String?, hostState: androidx.compose.material3.SnackbarHostState) {
    LaunchedEffect(error) {
        error?.let {
            hostState.showSnackbar(it)
        }
    }
}

@Composable
private fun ReaderSettingsDialog(
    viewModel: ReaderViewModel,
    settings: ReaderSettings,
    uiState: ReaderUiState,
    pane: androidx.compose.ui.unit.IntRect?,
    bottomWidth: androidx.compose.ui.unit.Dp,
    onDismiss: () -> Unit,
) {
    val content = (uiState as? ReaderUiState.Reading)?.document
    val text = content == null || content.body is ChapterBody.Text
    val comic = content?.body is ChapterBody.Images
    val comicRules by viewModel.comicPages.rules.collectAsStateWithLifecycle()
    ReaderAppearanceSheet(
        settings,
        when {
            text -> ReaderAppearanceMode.TEXT
            comic -> ReaderAppearanceMode.COMIC
            else -> ReaderAppearanceMode.FIXED_PAGE
        },
        onDismiss,
        bookId = viewModel.bookId,
        pane = pane,
        bottomWidth = bottomWidth,
        hasComicDefault = comic && comicRules?.defaultMode != null,
        clearComicDefault = { if (comic) viewModel.comicPages.clearDefault() },
        comicContent = if (comic) {
            { forBook, displayedSettings, updateGlobal ->
                ComicPageRuleControls(
                    viewModel.comicPages,
                    viewModel.comicReading,
                    displayedSettings,
                    forBook,
                    updateGlobal,
                    onDismiss,
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun ReaderImportDialogs(viewModel: ReaderViewModel) {
    val encodingPreview by viewModel.encodingPreview.collectAsStateWithLifecycle()
    val encodingBusy by viewModel.encodingBusy.collectAsStateWithLifecycle()
    val encodingChoice by viewModel.encodingChoice.collectAsStateWithLifecycle()
    val tocPreview by viewModel.tocPreview.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    encodingPreview?.let { preview ->
        io.shenread.core.ui.component.TextEncodingDialog(
            preview,
            encodingChoice,
            encodingBusy,
            "正在切换编码并重建目录",
            message,
            viewModel::selectEncoding,
            viewModel::confirmEncoding,
            viewModel::cancelEncoding,
        )
    }
    tocPreview?.let { preview ->
        ShenDialog(
            onDismissRequest = viewModel::dismissTocPreview,
            title = { Text("目录预览") },
            text = {
                Text(
                    preview.second.joinToString("\n"),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = { Button(onClick = { viewModel.rebuildToc(preview.first) }) { Text("应用目录") } },
            dismissButton = { TextButton(onClick = viewModel::dismissTocPreview) { Text("取消") } },
        )
    }
}

@Composable
private fun ReadingContent(
    reading: ReaderUiState.Reading,
    background: Painter,
    highlights: List<io.shenread.core.model.book.Highlight>,
    style: ReaderStyle,
    viewModel: ReaderViewModel,
    onOpenToc: () -> Unit,
    onOpenSettings: () -> Unit,
    isReadingAloud: Boolean,
    onToggleReadAloud: () -> Unit,
    onMore: () -> Unit,
) {
    val book by viewModel.book.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val toggleDayNight = rememberReaderDayNightAction()
    val capture = LocalReadingPositionCapture.current
    val turnEffect = rememberReadingPresentation(style.pageTurnEffect) { capture?.capture() }
    val state = viewModel.currentTextPresentation(reading)
    // 页码镜像：只用于底部数字，不参与 ViewModel 层状态
    val windowKey =
        listOf(
            state.chapter.index,
            state.document?.windowOffset,
            state.document?.revision,
            state.startAtOffset,
            state.navigationId,
            state.content,
        )
    val pages = remember(windowKey) { ReaderPageState() }

    // 换章后重新收集高亮
    LaunchedEffect(state.chapter.index) { viewModel.refreshHighlights() }

    val overlays = remember(highlights, style.textColorArgb) {
        highlights.map {
            HighlightOverlay(
                it.range.asIntRange(),
                io.shenread.core.model.book.AnnotationStyle.color(it.colorIndex),
                underline = true,
            )
        }
    }
    val canReturn by viewModel.canReturnFromSearch.collectAsStateWithLifecycle()
    if (turnEffect == ReaderPageTurnEffect.SCROLL && state.document != null) {
        key(state.chapter.bookId, state.navigationId) {
            ContinuousTextReader(
                state,
                style.copy(pageTurnEffect = turnEffect),
                background,
                overlays,
                viewModel,
                settings.autoTurnIntervalSeconds,
            )
        }
        ReadingFooter(
            state, 0, 0, onOpenToc, onOpenSettings,
            isReadingAloud, onToggleReadAloud, onMore, viewModel::openBookSearch,
            viewModel::returnFromSearch.takeIf { canReturn },
            { ReaderBookSearchActions(viewModel) }, Modifier.fillMaxSize(),
            viewModel::onRequestPreviousChapter, viewModel::onRequestNextChapter,
            bookTitle = book?.name.orEmpty(), headerColor = androidx.compose.ui.graphics.Color(style.textColorArgb),
            onToggleDayNight = toggleDayNight, isNight = settings.isNightReading(), background = background,
        )
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val columns = readerColumns(
            style.columnMode,
            maxWidth.value,
            maxHeight.value,
            style.textSizeSp * LocalDensity.current.fontScale,
            style.horizontalMarginDp,
            turnEffect == ReaderPageTurnEffect.SCROLL,
        )
        val side = if (columns == 1) ((maxWidth.value - 800f) / 2f).coerceAtLeast(0f) else 0f
        ReaderText(
            state,
            style.copy(
                columns = columns,
                horizontalMarginDp = style.horizontalMarginDp + side,
                pageTurnEffect = turnEffect,
            ),
            background,
            overlays,
            viewModel,
            windowKey,
            pages,
        )
    }

    ReadingPageSelection(state, viewModel, pages)

    ReadingFooter(
        state = state,
        page = pages.page,
        total = pages.total,
        onOpenToc = onOpenToc,
        onOpenSettings = onOpenSettings,
        isReadingAloud = isReadingAloud,
        onToggleReadAloud = onToggleReadAloud,
        onMore = onMore,
        onOpenSearch = viewModel::openBookSearch,
        onReturnSearch = viewModel::returnFromSearch.takeIf { canReturn },
        searchNavigation = { ReaderBookSearchActions(viewModel) },
        modifier = Modifier.fillMaxSize(),
        onPrevious = viewModel::onRequestPreviousChapter,
        onNext = viewModel::onRequestNextChapter,
        bookTitle = book?.name.orEmpty(), headerColor = androidx.compose.ui.graphics.Color(style.textColorArgb),
        onToggleDayNight = toggleDayNight, isNight = settings.isNightReading(), background = background,
    )
}

@Composable
private fun ReadingPageSelection(state: ReaderUiState.Reading, viewModel: ReaderViewModel, pages: ReaderPageState) {
    var translationText by remember(state.document) { mutableStateOf<String?>(null) }
    translationText?.let { ReaderSelectionTranslation(it) { translationText = null } }
    ReaderSelectionActions(
        pages.selection,
        state,
        viewModel,
        { pages.viewRef[0]?.clearSelection() },
        onTranslate = { translationText = it },
        selectAll = {
            pages.viewRef[0]?.applySelection(0, state.content.length)
            pages.selection = state.content.indices
        },
        anchor = pages.viewRef[0]?.selectionBoundsInWindow(),
    ) {
        pages.selection = null
    }
}

private class ReaderPageState {
    var page by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
    var selection by mutableStateOf<IntRange?>(null)
    val viewRef = arrayOfNulls<PaginatedTextView>(1)
    val initialized = booleanArrayOf(false)
}

@Composable
private fun ReaderText(
    state: ReaderUiState.Reading,
    style: ReaderStyle,
    background: Painter,
    overlays: List<HighlightOverlay>,
    viewModel: ReaderViewModel,
    windowKey: List<Any?>,
    pages: ReaderPageState,
) {
    val chrome = LocalReaderChrome.current
    val ready = LocalReaderReady.current
    val prefetched by viewModel.prefetched.collectAsStateWithLifecycle()
    ReadingViewportCapture {
        if (pages.initialized[0]) {
            pages.viewRef[0]?.let { view ->
                viewModel.recordTextPage(state.document, state.navigationId, view.currentReadingOffset())
            }
        }
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, pages) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) pages.viewRef[0]?.cancelPageTurn()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            pages.viewRef[0]?.cancelPageTurn()
        }
    }
    LaunchedEffect(prefetched, style, windowKey, pages.total) {
        prefetched?.let { pages.viewRef[0]?.prefetch(it.text) }
    }
    val speech by viewModel.readAloudState.collectAsStateWithLifecycle()
    val searchAnchor by viewModel.searchAnchor.collectAsStateWithLifecycle()
    val searchHit by viewModel.searchHit.collectAsStateWithLifecycle()
    val following = (speech.isPlaying || speech.isPaused) && !speech.isPreview
    val speechAnchor = speech.locator?.takeIf { following && speech.bookId == state.chapter.bookId.value }
    ReaderPageTurnSource(
        next = { pages.viewRef[0]?.requestNextPage() != false },
        previous = { pages.viewRef[0]?.requestPreviousPage() != false },
        canNext = { pages.viewRef[0]?.canTurnNext() != false },
        paused = { pages.selection != null },
    )
    LaunchedEffect(speechAnchor, windowKey) {
        val content = state.document
        val view = pages.viewRef[0]
        if (content != null && view != null && speechAnchor != null &&
            speechAnchor.chapterIndex == content.chapter.index && speechAnchor.revision == content.revision
        ) {
            val offset = speechAnchor.offset - content.canonicalStart - content.windowOffset
            if (offset in 0 until content.originalText.length) {
                val target = view.pageOfOffset(content.offsetMap.toDisplay(offset.toInt()))
                if (view.currentPage != target) view.seekToPage(target)
            }
        }
    }
    val density = LocalDensity.current
    val horizontalPadding = with(density) { style.horizontalMarginDp.dp.roundToPx() }
    val topPadding = with(density) { (READING_HEADER_HEIGHT + style.verticalMarginDp.dp).roundToPx() }
    val bottomPadding = with(density) { (READING_FOOTER_HEIGHT + style.verticalMarginDp.dp).roundToPx() }
    val insets = LocalReaderInsets.current
    val layoutDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val leftPadding = horizontalPadding + insets.getLeft(density, layoutDirection)
    val rightPadding = horizontalPadding + insets.getRight(density, layoutDirection)
    // 用章节做 key：换章时销毁旧控件、重建分页，不残留上一章状态
    key(state.chapter.bookId.value, windowKey) {
        AndroidView(
            factory = { context ->
                configureReaderView(PaginatedTextView(context), state, style, viewModel, pages, ready).apply {
                    setOnClickListener { chrome.visible = !chrome.visible }
                    pageBackground = background
                }
            },
            update = { view ->
                view.setContentPadding(
                    leftPadding,
                    topPadding + insets.getTop(density),
                    rightPadding,
                    bottomPadding + insets.getBottom(density),
                )
                view.updateChapterBoundaries(state)
                view.pageBackground = background
                if (view.style != style) view.style = style
                // 正文是异步加载的：factory 执行时 state.content 通常还是空的。
                // 只在 factory 里赋值会导致「永远空白」—— 章节标题与页码都正常，
                // 但正文一个字都不显示。必须在 update 里同步。
                // （text 的 setter 对相同值会直接返回，不会重置分页状态）
                view.text = state.content
                view.highlights = overlays + spokenHighlight(state.document, speechAnchor) +
                    bookSearchHighlight(state.document, searchHit.takeIf { searchAnchor != null }, HIGHLIGHT_COLORS[0])
            },
            modifier = Modifier
                .testTag("book-reader-text")
                // Safe areas and labels are content padding; paper and snapshots remain full-screen.
                .fillMaxSize(),
        )
    }
}

internal fun spokenHighlight(content: ChapterContent?, anchor: ReadingLocator?): List<HighlightOverlay> {
    if (content == null || anchor == null || anchor.chapterIndex != content.chapter.index ||
        anchor.revision != content.revision
    ) {
        return emptyList()
    }
    val base = content.canonicalStart + content.windowOffset
    val start = (anchor.offset - base).coerceIn(0, content.originalText.length.toLong()).toInt()
    val end = ((anchor.endOffset ?: anchor.offset) - base).coerceIn(0, content.originalText.length.toLong()).toInt()
    if (end <= start) return emptyList()
    return listOf(
        HighlightOverlay(
            content.offsetMap.toDisplay(start) until content.offsetMap.toDisplay(end, true),
            HIGHLIGHT_COLORS[0],
        ),
    )
}

private fun configureReaderView(
    view: PaginatedTextView,
    state: ReaderUiState.Reading,
    style: ReaderStyle,
    viewModel: ReaderViewModel,
    pages: ReaderPageState,
    ready: () -> Unit,
): PaginatedTextView = view.apply {
    pages.viewRef[0] = this
    onPageTurnError = { message ->
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
    }
    onSelectionConfirmed = { pages.selection = it }
    onSelectionChanged = { if (it == null) pages.selection = null }
    this.style = style
    this.onPageChanged = { current, pageCount ->
        pages.page = current
        pages.total = pageCount
        if (pages.initialized[0]) viewModel.recordTextPage(state.document, state.navigationId, currentReadingOffset())
    }
    this.onRequestNextChapter = viewModel::onRequestNextChapter
    this.onRequestPreviousChapter = viewModel::onRequestPreviousChapter
    this.onPaginationFinished = { pageCount ->
        postOnAnimation { ready() }
        if (pageCount > 0 && !pages.initialized[0]) {
            pages.initialized[0] = true
            seekToOffset(viewModel.resumeDisplayOffset(state))
        }
    }
    this.text = state.content
}

private fun PaginatedTextView.updateChapterBoundaries(state: ReaderUiState.Reading) {
    hasNextChapter = state.chapter.index < state.chapterCount - 1 || state.document?.let {
        it.windowOffset + it.originalText.length < it.chapterLength
    } == true
    hasPreviousChapter = state.chapter.index > 0 || (state.document?.windowOffset ?: 0L) > 0L
}

@Composable
@Suppress("LongMethod") // Selection actions and the anchored lookup share one lifecycle.
internal fun ReaderSelectionActions(
    range: IntRange?,
    state: ReaderUiState.Reading,
    viewModel: ReaderViewModel,
    clearSelection: () -> Unit,
    selectAll: () -> Unit,
    anchor: android.graphics.Rect? = null,
    onTranslate: (String) -> Unit,
    onClear: () -> Unit,
) {
    val marks by viewModel.highlights.collectAsStateWithLifecycle()
    val existing = range?.let { selectedTextAnnotation(marks, it) }
    var pendingMark by remember(state.document) { mutableStateOf<Pair<IntRange, String>?>(null) }
    var editingMark by remember(state.document) { mutableStateOf<io.shenread.core.model.book.Highlight?>(null) }
    var lookupWord by remember(state.document, range) { mutableStateOf("") }
    fun finishMark() {
        pendingMark = null
        editingMark = null
        viewModel.cancelSelection()
        clearSelection()
        onClear()
    }
    pendingMark?.let { (selectedRange, quote) ->
        val mark = editingMark
        HighlightEditor(
            mark?.locator?.quote?.takeIf { it.isNotBlank() } ?: quote,
            note = mark?.note,
            save = { note, saved ->
                if (mark == null) {
                    viewModel.addHighlight(selectedRange, note = note, saved = saved)
                } else {
                    viewModel.updateHighlightNote(mark.id, note, saved)
                }
            },
            dismiss = ::finishMark,
            delete = mark?.let {
                {
                    viewModel.removeHighlight(it.id)
                    finishMark()
                }
            },
        )
    }
    range?.takeIf { pendingMark == null }?.let { range ->
        val context = LocalContext.current
        ReaderSelectionMenu(
            anchor = anchor,
            lookup = {
                lookupWord = if (lookupWord.isEmpty()) {
                    state.content.substring(range.first, range.last + 1).trim()
                } else {
                    ""
                }
            },
            closeLookup = { lookupWord = "" },
            lookupContent = if (lookupWord.isNotEmpty()) {
                val selectedWord = lookupWord
                { host ->
                    DictionaryPanel(selectedWord, { lookupWord = "" }, host, onTranslate = {
                        onTranslate(selectedWord)
                        viewModel.cancelSelection()
                        clearSelection()
                        onClear()
                    }) { word ->
                        viewModel.cancelSelection()
                        clearSelection()
                        onClear()
                        viewModel.updateBookSearch(io.shenread.core.model.book.BookSearchQuery(text = word))
                        viewModel.openBookSearch()
                    }
                }
            } else {
                null
            },
            markLabel = if (existing == null) "标注" else "编辑标注",
            mark = {
                editingMark = existing
                pendingMark = range to state.content.substring(range.first, range.last + 1)
            },
            dismiss = {
                viewModel.cancelSelection()
                clearSelection()
                onClear()
            },
            copy = {
                viewModel.copySelection(range)
                clearSelection()
                onClear()
            },
            readAloud = {
                viewModel.readAloudFromSelection(range)
                clearSelection()
                onClear()
            },
            selectAll = selectAll,
            nativeSelection = true,
            share = {
                shareSelectedText(context, state.content.substring(range.first, range.last + 1))
                clearSelection()
                onClear()
            },
            edit = (
                {
                    viewModel.editSelection(range)
                    clearSelection()
                    onClear()
                }
                ).takeIf { state.document?.isLocal == true && state.document.body is ChapterBody.Text },
        )
    }
}

@Composable
private fun ReadingFooter(
    state: ReaderUiState.Reading,
    page: Int,
    total: Int,
    onOpenToc: () -> Unit,
    onOpenSettings: () -> Unit,
    isReadingAloud: Boolean,
    onToggleReadAloud: () -> Unit,
    onMore: () -> Unit,
    onOpenSearch: () -> Unit,
    onReturnSearch: (() -> Unit)?,
    searchNavigation: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onPrevious: () -> Unit = {},
    onNext: () -> Unit = {},
    bookTitle: String = "",
    headerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onToggleDayNight: () -> Unit,
    isNight: Boolean,
    background: Painter,
) {
    val position = buildString {
        append(state.chapter.index + 1).append('/').append(state.chapterCount)
        if (total > 0) append(" · ").append(page + 1).append('/').append(total)
    }
    Box(modifier) {
        ReaderChrome(
            bookTitle.ifBlank {
                state.chapter.title
            },
            position, onPrevious, onNext, onOpenToc, onOpenSettings, onMore, onOpenSearch,
            onAudio = onToggleReadAloud,
            audioLabel = if (isReadingAloud) "听书中" else "听书·自动",
            chapter = state.chapter.title.takeUnless { it == "全文" }, headerColor = headerColor,
            onToggleDayNight = onToggleDayNight, isNight = isNight, background = background,
        ) {
            if (onReturnSearch != null) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = onReturnSearch, Modifier.testTag("book-search-return")) { Text("返回阅读处") }
                    searchNavigation()
                }
            }
        }
    }
}

/** 高亮色板：低饱和，夜间模式下也不刺眼。 */
private val HIGHLIGHT_COLORS = listOf(
    androidx.compose.ui.graphics.Color(0x66FFE082),
    androidx.compose.ui.graphics.Color(0x6681C784),
    androidx.compose.ui.graphics.Color(0x66E57373),
    androidx.compose.ui.graphics.Color(0x6664B5F6),
).map { it.toArgb() }

@Composable
private fun TocSheet(
    chapters: List<BookChapter>,
    currentIndex: Int,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit,
    reader: ReaderViewModel,
    book: io.shenread.core.model.book.Book?,
    bookmarks: List<Bookmark>,
    showProgress: Boolean,
) {
    val highlights by reader.allHighlights.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var reversed by rememberSaveable { mutableStateOf(false) }
    val filteredChapters = remember(chapters, query, reversed) { orderedDirectory(chapters, query, reversed) }
    val selected = remember(filteredChapters, currentIndex) {
        filteredChapters.indexOfFirst { it.index == currentIndex }
    }
    val listState = rememberReaderDirectoryListState(selected, filteredChapters.size, query, reversed)
    ReaderNavigationDrawer(
        book, bookmarks, bookmarks.firstOrNull { it.matchesPosition(reader.correctionSnapshot()?.first) },
        { reader.addBookmark() }, {
            reader.onJumpToBookmark(it)
            onDismiss()
        }, reader::removeBookmark,
        reader::updateBookmarkNote, onDismiss,
        annotations = {
            ReaderHighlights(highlights, {
                reader.onJumpToHighlight(it)
                onDismiss()
            }, reader::removeHighlight, reader::updateHighlightNote)
        },
    ) {
        if (showProgress) ReaderProgressControls(reader, onDismiss)
        ReaderDirectoryToolbar(query, { query = it }, reversed, { reversed = it })
        if (chapters.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { Text("暂无目录") }
        } else if (filteredChapters.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { Text("没有匹配的目录") }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("reader-toc-list"),
                overscrollEffect = null,
            ) {
                itemsIndexed(filteredChapters, key = { _, c -> c.index }) { _, chapter ->
                    SourceChapterDirectoryRow(chapter, chapter.index == currentIndex) { onJump(chapter.index) }
                }
            }
        }
    }
}

@Composable
private fun ReaderProgressControls(reader: ReaderViewModel, onDismiss: () -> Unit) {
    val progress by reader.progress.collectAsStateWithLifecycle()
    val canReturn by reader.canReturn.collectAsStateWithLifecycle()
    var fraction by remember(progress) { androidx.compose.runtime.mutableFloatStateOf(progress.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        io.shenread.core.designsystem.component.Slider(
            value = fraction,
            onValueChange = { fraction = it },
            modifier = Modifier.fillMaxWidth().testTag("reader-directory-progress")
                .semantics { contentDescription = "全书进度" },
            onValueChangeFinished = {
                reader.jumpToFraction(fraction.toDouble())
                onDismiss()
            },
        )
        if (canReturn) {
            TextButton(onClick = {
                reader.returnFromJump()
                onDismiss()
            }) { Text("返回跳转前位置") }
        }
    }
}

@Composable
private fun rememberPageOriginalExport(name: String?, origin: String?, viewModel: ReaderViewModel): () -> Unit {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(
            when (origin) {
                "loc_book:pdf" -> "application/pdf"
                "loc_book:azw4" -> "application/octet-stream"
                "loc_book:cbr" -> "application/vnd.comicbook-rar"
                "loc_book:rar" -> "application/vnd.rar"
                "loc_book:7z" -> "application/x-7z-compressed"
                else -> "application/zip"
            },
        ),
    ) { uri -> uri?.let { viewModel.exportPageOriginal(it.toString()) } }
    return {
        launcher.launch(
            (name ?: "图书") + when (origin) {
                "loc_book:pdf" -> ".pdf"
                "loc_book:azw4" -> ".azw4"
                "loc_book:cbr" -> ".cbr"
                "loc_book:rar" -> ".rar"
                "loc_book:7z" -> ".7z"
                else -> ".cbz"
            },
        )
    }
}
