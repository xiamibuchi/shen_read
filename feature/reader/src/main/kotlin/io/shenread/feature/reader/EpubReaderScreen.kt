package io.shenread.feature.reader

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.epub.EpubRenderState
import io.shenread.core.epub.EpubSurface
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.forReaderWindow
import io.shenread.core.model.settings.isNightReading
import io.shenread.core.model.settings.resolvedBackground
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.StatusPage
import io.shenread.core.ui.component.rememberReaderBackgroundPainter
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

@Composable
internal fun EpubReaderScreen(
    book: Book,
    initialSettings: ReaderSettings,
    modifier: Modifier = Modifier,
    onBookInfo: () -> Unit,
    viewModel: EpubReaderViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val storedSettings by viewModel.settings.collectAsStateWithLifecycle()
    val resolved by viewModel.settingsResolved.collectAsStateWithLifecycle()
    val settings = (if (resolved) storedSettings else initialSettings).forReaderWindow(
        LocalConfiguration.current.smallestScreenWidthDp,
    )
    val location by viewModel.location.collectAsStateWithLifecycle()
    val bookmarks by viewModel.bookmarks.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val pendingRestore by viewModel.pendingRestore.collectAsStateWithLifecycle()
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val snackbar = remember { SnackbarHostState() }
    var panel by rememberSaveable { mutableStateOf(if (viewModel.openTocOnStart) "toc" else "") }
    var showReadAloud by rememberSaveable { mutableStateOf(false) }
    var showListeningMenu by rememberSaveable { mutableStateOf(false) }
    val mobi = book.origin == "loc_book:mobi"
    val extension = (state as? EpubReaderState.Ready)?.original?.originalExtension ?: if (mobi) "mobi" else "epub"
    val exports = rememberEpubExports(book, viewModel, mobi)
    val chrome = LocalReaderChrome.current
    val ready = state as? EpubReaderState.Ready
    var novelStart by remember(ready?.session) { mutableStateOf<Pair<Int, EpubLocation?>?>(null) }
    ReaderMoreContent {
        ReaderBookMenu(
            book, {
                panel = ""
                chrome.visible = false
            }, {
                viewModel.flush()
                onBookInfo()
            }, {}, {},
            onExport = exports.book, onBackup = exports.backup,
            onEditChapter = viewModel::editChapter.takeUnless { mobi },
            onExportOriginal = { exports.original("${book.name}.$extension") },
            onTranslateNovel = if (ready?.session?.reflowable == true && !pendingRestore) {
                {
                    val entry = location?.epub ?: ready.initial
                    val index = ready.session.metadata.readingOrder.indexOfFirst {
                        it.href.substringBefore('#') == entry?.href?.substringBefore('#')
                    }.coerceAtLeast(0)
                    novelStart = index to entry
                }
            } else {
                null
            },
        )
    }
    CorrectionEditor(viewModel.correction)
    EpubReaderEffects(viewModel, snackbar, message)
    EpubSettingsViewport(
        book, state, settings, location, snackbar, viewModel, modifier, panel, pendingRestore,
        { showListeningMenu = true }, { panel = it },
    )
    EpubReaderPageTurns(
        viewModel,
        state,
        settings,
        snackbar,
        paused = panel.isNotEmpty() || showReadAloud || showListeningMenu || pendingRestore ||
            novelStart != null,
    )
    ReaderListeningMenu(
        visible = showListeningMenu,
        intervalSeconds = settings.autoTurnIntervalSeconds,
        onListen = { showReadAloud = true },
        onDismiss = { showListeningMenu = false },
    )
    if (ready != null) {
        novelStart?.let { (index, entry) ->
            NovelTranslationReader(
                book.id.value,
                settings.textSizeSp,
                open = { viewModel.novelReadingPage(ready, index, entry) },
                onDismiss = { novelStart = null },
            )
        }
    }
    if (pendingRestore && ready != null) {
        EpubRestoreDialog(message, viewModel::continueFromBeginning) {
            viewModel.keepSavedPosition()
            backDispatcher?.onBackPressed()
        }
    }
    if (!pendingRestore) {
        EpubReaderPanels(book, ready, settings, location, bookmarks, viewModel, panel) { panel = "" }
    }
    if (ready != null && !pendingRestore) {
        io.shenread.feature.reader.aloud.ReadAloudHost(
            book.id.value, book, showReadAloud,
            { showReadAloud = true }, { showReadAloud = false }, viewModel::toggleReadAloud, viewModel::addBookmark,
            { panel = "toc" },
            bookmarks,
            viewModel::removeBookmark,
            viewModel::updateBookmarkNote,
            readingPosition = location,
            onJumpBookmark = viewModel::jumpToBookmark,
        )
    }
}

@Composable
private fun EpubSettingsViewport(
    book: Book,
    state: EpubReaderState,
    settings: ReaderSettings,
    location: ReadingLocator?,
    snackbar: SnackbarHostState,
    viewModel: EpubReaderViewModel,
    modifier: Modifier,
    panel: String,
    pendingRestore: Boolean,
    onListen: () -> Unit,
    onPanel: (String) -> Unit,
) {
    ReaderSettingsFrame(
        open = panel == "settings" && !pendingRestore,
        reader = {
            EpubReaderContent(book, state, settings, location, snackbar, viewModel, modifier, onListen, onPanel)
        },
        settings = { pane, bottomWidth ->
            ReaderAppearanceSheet(
                settings,
                epubAppearanceMode(state as? EpubReaderState.Ready),
                { onPanel("") },
                bookId = book.id,
                pane = pane,
                bottomWidth = bottomWidth,
            )
        },
    )
}

@Composable
private fun EpubReaderPanels(
    book: Book,
    ready: EpubReaderState.Ready?,
    settings: ReaderSettings,
    location: ReadingLocator?,
    bookmarks: List<Bookmark>,
    viewModel: EpubReaderViewModel,
    panel: String,
    onDismiss: () -> Unit,
) {
    if (ready != null) {
        EpubSelectionMenu(ready.session, viewModel, book.origin != "loc_book:mobi")
        EpubNoteDialog(ready.session, settings)
        EpubImageDialog(ready.session)
    }
    EpubBookSearchPanel(viewModel)
    when (panel) {
        "toc" -> if (ready != null) {
            EpubToc(book, ready.session.metadata, location, bookmarks, viewModel, onDismiss)
        }
    }
}

@Composable
private fun EpubRestoreDialog(message: String?, onContinue: () -> Unit, onReturn: () -> Unit) {
    ShenDialog(
        onDismissRequest = {},
        title = { Text("原阅读位置暂时无法恢复") },
        text = {
            Column {
                Text("图书版本或正文资源已变化，原进度和书签已保留。确认从开头阅读后才会更新进度。")
                message?.let { Text(it, Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = { Button(onClick = onContinue) { Text("从开头阅读") } },
        dismissButton = { TextButton(onClick = onReturn) { Text("返回") } },
    )
}

private fun epubAppearanceMode(ready: EpubReaderState.Ready?): ReaderAppearanceMode {
    if (ready?.session?.reflowable == false) return ReaderAppearanceMode.FIXED_EPUB
    return ReaderAppearanceMode.EPUB_REFLOW
}

@Composable
private fun EpubReaderEffects(viewModel: EpubReaderViewModel, snackbar: SnackbarHostState, message: String?) {
    LaunchedEffect(message) {
        message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.onResume()
                Lifecycle.Event.ON_PAUSE -> viewModel.onPause()
                Lifecycle.Event.ON_STOP -> viewModel.flush()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            viewModel.onPause()
        }
    }
}

@Composable
private fun EpubReaderPageTurns(
    viewModel: EpubReaderViewModel,
    state: EpubReaderState,
    settings: ReaderSettings,
    snackbar: SnackbarHostState,
    paused: Boolean,
) {
    val speech by viewModel.readAloudState.collectAsStateWithLifecycle()
    val speechPlaying = speech.isPlaying && speech.bookId == viewModel.readingBookId
    val session = (state as? EpubReaderState.Ready)?.session
    val pageTurns = LocalReaderPageTurn.current
    ReaderPageTurnSource(
        next = { session?.forward() == true },
        previous = { session?.backward() == true },
        canNext = { true },
    )
    ReaderAutoTurnLayer(
        pageTurns,
        settings,
        paused || speechPlaying,
        onIntervalChange = viewModel::updateAutoTurnInterval,
    ) { snackbar.showSnackbar(it) }
    ReaderVolumeKeyPageTurn(pageTurns, settings.volumeKeyPageTurn, blocked = speechPlaying)
}

@Composable
private fun EpubReaderContent(
    book: Book,
    state: EpubReaderState,
    settings: ReaderSettings,
    location: ReadingLocator?,
    snackbar: SnackbarHostState,
    viewModel: EpubReaderViewModel,
    modifier: Modifier,
    onReadAloud: () -> Unit,
    onPanel: (String) -> Unit,
) {
    val ready = LocalReaderReady.current
    val appearanceFiles = rememberReaderAppearanceFiles(settings)
    val settingsResolved by viewModel.settingsResolved.collectAsStateWithLifecycle()
    if (state is EpubReaderState.Ready && Perf.sink != null) {
        Perf.mark(
            if (settingsResolved &&
                appearanceFiles.ready
            ) {
                "reader.resources.ready"
            } else {
                "reader.resources.waiting"
            },
        )
    }
    var lookupWord by remember { mutableStateOf("") }
    EpubDictionaryPopover(lookupWord, viewModel) { lookupWord = "" }
    val session = (state as? EpubReaderState.Ready)?.session
    var renderer by remember(
        session,
        settings.pageTurnEffect == io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL,
    ) {
        mutableStateOf<EpubRenderState>(EpubRenderState.Loading)
    }
    var mounted by remember(session) { mutableStateOf(false) }
    EpubReadinessEffect(state, renderer, ready) {
        renderer = EpubRenderState.Error("正文加载超时，请重试", viewModel::open)
    }
    LaunchedEffect(session, settingsResolved, appearanceFiles.ready) {
        if (session != null && settingsResolved && appearanceFiles.ready) {
            // Commit the loading frame before synchronous Fragment/WebView construction starts.
            withFrameNanos { }
            withFrameNanos { }
            mounted = true
        }
    }
    val background = settings.resolvedBackground()
    val paper = rememberReaderBackgroundPainter(background, appearanceFiles.image?.path)
    Box(modifier.fillMaxSize().drawBehind { with(paper) { draw(size) } }) {
        EpubViewport(
            state,
            book,
            location,
            settings,
            viewModel,
            EpubViewportResources(appearanceFiles, settingsResolved && appearanceFiles.ready && mounted, paper),
            { lookupWord = it.trim() },
            { renderer = it },
        )
        if (renderer.showsReaderChrome()) {
            EpubReaderChrome(book, state, settings, location, viewModel, paper, onReadAloud, onPanel)
        }
        if (state is EpubReaderState.Ready) {
            EpubRenderNotice(renderer, paper, Modifier.align(Alignment.TopCenter))
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 24.dp))
    }
}

private fun EpubRenderState.showsReaderChrome() = this == EpubRenderState.Ready || this is EpubRenderState.ChapterNotice

@Composable
private fun EpubReadinessEffect(
    state: EpubReaderState,
    renderer: EpubRenderState,
    ready: () -> Unit,
    onTimeout: () -> Unit,
) {
    val timeout by androidx.compose.runtime.rememberUpdatedState(onTimeout)
    LaunchedEffect(state, renderer) {
        if (renderer == EpubRenderState.Ready || renderer is EpubRenderState.Error || state is EpubReaderState.Error) {
            ready()
        }
        Perf.mark(if (renderer == EpubRenderState.Ready) "reader.interactive" else "reader.loading")
        if (state is EpubReaderState.Ready && renderer == EpubRenderState.Loading) {
            kotlinx.coroutines.delay(EPUB_RENDER_TIMEOUT_MS)
            timeout()
        }
    }
}

@Composable
private fun EpubRenderNotice(
    renderer: EpubRenderState,
    paper: androidx.compose.ui.graphics.painter.Painter,
    modifier: Modifier,
) {
    when (renderer) {
        is EpubRenderState.ChapterNotice -> ReaderLoadNotice(
            renderer.message,
            modifier.padding(horizontal = 16.dp, vertical = READING_HEADER_HEIGHT),
            retry = renderer.retry,
        )

        EpubRenderState.Loading, is EpubRenderState.Error -> EpubLoadingOverlay(renderer, paper)

        EpubRenderState.Ready -> Unit
    }
}

@Composable
private fun EpubDictionaryPopover(word: String, viewModel: EpubReaderViewModel, onDismiss: () -> Unit) {
    if (word.isEmpty()) return
    DictionaryPopover(word, null, onDismiss) { query ->
        viewModel.updateBookSearch(io.shenread.core.model.book.BookSearchQuery(text = query))
        viewModel.openBookSearch()
    }
}

private data class EpubViewportResources(
    val files: ReaderAppearanceFiles,
    val ready: Boolean,
    val paper: androidx.compose.ui.graphics.painter.Painter,
)

@Composable
private fun EpubViewport(
    state: EpubReaderState,
    book: Book,
    location: ReadingLocator?,
    settings: ReaderSettings,
    viewModel: EpubReaderViewModel,
    resources: EpubViewportResources,
    onLookup: (String) -> Unit,
    onRenderState: (EpubRenderState) -> Unit,
) {
    val chrome = LocalReaderChrome.current
    val requestedScroll = settings.pageTurnEffect == io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL
    val scroll = io.shenread.core.ui.component.rememberReadingPresentation(requestedScroll) {
        viewModel.captureReadingPosition()
    }
    val presentation = if (requestedScroll == scroll) {
        settings
    } else {
        settings.copy(
            pageTurnEffect = if (scroll) {
                io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL
            } else {
                io.shenread.core.model.settings.ReaderPageTurnEffect.NONE
            },
        )
    }
    Box(Modifier.fillMaxSize().testTag("epub-reader-viewport")) {
        when (state) {
            EpubReaderState.Loading -> ReaderLoadingPage(chrome::requestBack)

            is EpubReaderState.Error -> EpubErrorPage(state.message, viewModel::open)

            is EpubReaderState.Ready -> if (resources.ready) {
                // Isolate readiness callbacks of a replaced session/renderer from its successor.
                key(
                    state.session,
                    scroll,
                ) {
                    var acceptsPositions by remember { mutableStateOf(true) }
                    DisposableEffect(Unit) { onDispose { acceptsPositions = false } }
                    EpubSurface(
                        state.session,
                        viewModel.location.value?.epub ?: location?.epub ?: state.initial,
                        presentation,
                        { if (acceptsPositions) viewModel.record(it) },
                        Modifier.fillMaxSize(),
                        resources = io.shenread.core.epub.EpubAppearanceResources(
                            resources.files.font,
                            resources.files.image,
                        ),
                        onLookup = onLookup,
                        onEdit = viewModel::editSelection.takeIf { book.origin == "loc_book:epub" },
                        onReadAloud = viewModel::startReadAloud,
                        onCenterTap = { chrome.visible = !chrome.visible },
                        preparePages = !chrome.visible,
                        contentBottomInset = READING_FOOTER_HEIGHT,
                        contentInsets = LocalReaderInsets.current.asPaddingValues(), pageBackground = resources.paper,
                        contentTopInset = READING_HEADER_HEIGHT,
                        onRenderState = onRenderState,
                    )
                }
            }
        }
    }
}

@Composable
private fun EpubReaderChrome(
    book: Book,
    state: EpubReaderState,
    settings: ReaderSettings,
    location: ReadingLocator?,
    viewModel: EpubReaderViewModel,
    paper: androidx.compose.ui.graphics.painter.Painter,
    onReadAloud: () -> Unit,
    onPanel: (String) -> Unit,
) {
    val session = (state as? EpubReaderState.Ready)?.session
    val background = settings.resolvedBackground()
    val progress = location?.epub?.totalProgression?.let { it.percent().toString() + "%" }.orEmpty()
    val canReturn by viewModel.canReturnFromSearch.collectAsStateWithLifecycle()
    ReaderChrome(
        book.name,
        if (settings.showChapterName) (location?.epub?.title ?: book.name) + " · " + progress else progress,
        { session?.backward() },
        { session?.forward() },
        { onPanel("toc") },
        { onPanel("settings") },
        { onPanel("more") },
        onSearch = ({ viewModel.openBookSearch() }).takeIf { session?.searchable == true },
        onAudio = onReadAloud,
        audioLabel = "听书·自动",
        chapter = session?.metadata?.readerChapterLabel(location?.epub),
        headerColor = androidx.compose.ui.graphics.Color(background.textArgb),
        onToggleDayNight = rememberReaderDayNightAction(),
        isNight = settings.isNightReading(), quietPosition = progress, background = paper,
    ) {
        if (canReturn) {
            val search by viewModel.bookSearchState.collectAsStateWithLifecycle()
            Row {
                TextButton(onClick = viewModel::returnFromSearch, Modifier.testTag("book-search-return")) {
                    Text("返回阅读处")
                }
                BookSearchNavigationActions(
                    search,
                    viewModel::previousSearchHit,
                    viewModel::nextSearchHit,
                    viewModel::openBookSearch,
                )
            }
        }
    }
}

@Composable
private fun EpubLoadingOverlay(renderer: EpubRenderState, paper: androidx.compose.ui.graphics.painter.Painter) {
    val chrome = LocalReaderChrome.current
    val overlay = Modifier.fillMaxSize().drawBehind { with(paper) { draw(size) } }.testTag("reader-loading")
    Box(overlay) {
        Box(
            Modifier.matchParentSize().pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            },
        )
        val failure = renderer as? EpubRenderState.Error
        if (failure == null) ReaderLoadingPage(chrome::requestBack) else EpubErrorPage(failure.message, failure.retry)
    }
}

@Composable
private fun EpubErrorPage(message: String, onRetry: () -> Unit) {
    StatusPage("阅读失败", LocalReaderChrome.current::requestBack, onRefresh = onRetry) {
        ErrorContent(message, onRetry = onRetry)
    }
}

private const val EPUB_RENDER_TIMEOUT_MS = 30_000L

private const val PERCENT_SCALE = 100
private const val MAX_TOC_INDENT = 6
private fun Double.percent(): Int = (this * PERCENT_SCALE).toInt()

private fun EpubMetadata.tocRows(): List<Pair<Int, EpubTocEntry>> = buildList {
    fun visit(entries: List<EpubTocEntry>, depth: Int) {
        entries.forEach {
            add(depth to it)
            visit(it.children, depth + 1)
        }
    }
    visit(tableOfContents.ifEmpty { readingOrder.map { EpubTocEntry(it.title ?: it.href, it) } }, 0)
}

@Composable
private fun EpubToc(
    book: Book,
    metadata: EpubMetadata,
    current: ReadingLocator?,
    bookmarks: List<Bookmark>,
    reader: EpubReaderViewModel,
    dismiss: () -> Unit,
) {
    val highlights by reader.highlights.collectAsStateWithLifecycle()
    val rows = remember(metadata) { metadata.tocRows() }
    var query by rememberSaveable { mutableStateOf("") }
    var reversed by rememberSaveable { mutableStateOf(false) }
    val shown = remember(rows, query, reversed) {
        val matching = rows.withIndex().filter { it.value.second.title.contains(query.trim(), ignoreCase = true) }
        if (reversed) matching.asReversed() else matching
    }
    val currentHref = current?.epub?.href
    val activeIndex = remember(rows, currentHref) {
        currentHref?.let { href ->
            rows.indexOfFirst { it.second.location?.href == href }.takeIf { it >= 0 }
                ?: rows.indexOfFirst { it.second.location?.href?.substringBefore('#') == href.substringBefore('#') }
        } ?: -1
    }
    val selected = remember(shown, activeIndex) { shown.indexOfFirst { it.index == activeIndex } }
    val list = rememberReaderDirectoryListState(selected, shown.size, query, reversed)
    ReaderNavigationDrawer(
        book, bookmarks, bookmarks.firstOrNull { it.matchesPosition(current) },
        reader::addBookmark, {
            reader.jumpToBookmark(it)
            dismiss()
        }, reader::removeBookmark, reader::updateBookmarkNote, dismiss,
        annotations = {
            ReaderHighlights(highlights, {
                reader.jumpToHighlight(it)
                dismiss()
            }, reader::removeHighlight, reader::updateHighlightNote)
        },
    ) {
        ReaderDirectoryToolbar(query, { query = it }, reversed, { reversed = it })
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Text(if (rows.isEmpty()) "暂无目录" else "没有匹配的目录")
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).testTag("reader-toc-list"),
            state = list,
            overscrollEffect = null,
        ) {
            items(shown.size, key = { shown[it].index }) { index ->
                val (depth, entry) = shown[index].value
                ReaderDirectoryRow(
                    entry.title,
                    index == selected,
                    titleIndent = (depth.coerceAtMost(MAX_TOC_INDENT) * 16).dp,
                ) {
                    entry.location?.let {
                        reader.jump(it)
                        dismiss()
                    }
                }
            }
        }
    }
}

private class EpubExports(val original: (String) -> Unit, val book: () -> Unit, val backup: () -> Unit)

@Composable
private fun rememberEpubExports(book: Book, viewModel: EpubReaderViewModel, mobi: Boolean): EpubExports {
    val original = rememberReflowableExport(mobi, viewModel::export)
    val corrected = rememberCorrectedExport(true, book.name, viewModel::exportCorrected)
    val exportBook = io.shenread.core.ui.component.rememberBookExport(
        book.id,
        viewModel.exports,
        includeBackups = false,
        correctedExport = corrected.takeUnless { mobi },
    )
    val backup = io.shenread.core.ui.component.rememberBookExport(book.id, viewModel.exports, backupOnly = true)
    return EpubExports(original, exportBook, backup)
}

@Composable
private fun rememberReflowableExport(mobi: Boolean, onExport: (String) -> Unit): (String) -> Unit {
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(if (mobi) "application/octet-stream" else "application/epub+zip"),
    ) { it?.let { uri -> onExport(uri.toString()) } }
    return { name -> launcher.launch(name) }
}
