package io.shenread.feature.bookshelf

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.LocalRootNavigation
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import io.shenread.core.ui.component.EmptyContent
import io.shenread.core.ui.component.LoadingContent
import io.shenread.core.ui.component.PrivacyUnlockDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
// The shelf and its auxiliary pages share file launchers and message handling.
@Suppress("CognitiveComplexMethod", "LongMethod")
@Composable
fun BookshelfScreen(
    onBookClick: (BookId) -> Unit,
    onSearchClick: () -> Unit,
    onSourceClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BookshelfViewModel = hiltViewModel(),
    onReadBook: (BookId) -> Unit = onBookClick,
    onSwitchSource: (BookId) -> Unit = {},
    onDownloadsClick: () -> Unit = {},
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    val choosing by viewModel.selectionMode.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val message by viewModel.message.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val history by viewModel.history.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    ShelfGroupMessage(viewModel)
    val openedGroup by viewModel.selectedGroup.collectAsStateWithLifecycle()
    val dragState = remember { ShelfDragState() }
    LaunchedEffect(openedGroup) { if (openedGroup <= 0) dragState.folderExited = false }
    val pager = rememberPagerState(initialPage = if (history) 1 else 0) { 2 }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { page ->
            if (viewModel.history.value != (page == 1)) viewModel.setHistory(page == 1)
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val files = rememberShelfFiles(viewModel, snackbar, onBookClick)
    val cleanupPlan by viewModel.duplicateCleanupPlan.collectAsStateWithLifecycle()
    val cleanupBusy by viewModel.duplicateCleanupBusy.collectAsStateWithLifecycle()
    val sessionDetails by viewModel.sessionDetails.collectAsStateWithLifecycle()
    io.shenread.core.ui.component.ReadingSessionDetailsDialog(
        sessions = sessionDetails,
        onDelete = viewModel::deleteReadingSessions,
        onDismiss = viewModel::closeReadingSessions,
    )
    io.shenread.core.ui.component.DuplicateCleanupDialog(
        cleanupPlan,
        cleanupBusy,
        viewModel::deleteDuplicateBooks,
        viewModel::mergeDuplicateBooks,
        viewModel::closeDuplicateCleanup,
    )
    val shelfSender: ShelfSendViewModel = hiltViewModel()
    var backupPage by rememberSaveable { mutableStateOf(false) }
    var libraryPage by rememberSaveable { mutableStateOf<String?>(null) }
    var shelfSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var unlockDialog by remember { mutableStateOf(false) }
    BackHandler(choosing) { viewModel.setSelectionMode(false) }
    BackHandler(backupPage) { backupPage = false }
    LaunchedEffect(message) {
        message?.let {
            val result = snackbar.showSnackbar(
                it,
                actionLabel = if (viewModel.undoArchiveIds.value.isEmpty()) null else "撤销",
            )
            if (result == SnackbarResult.ActionPerformed) viewModel.undoArchive()
            viewModel.clearMessage()
        }
    }
    CompositionLocalProvider(LocalShelfDragState provides dragState) {
        ShelfDialogsHost(viewModel, onReadBook, onBookClick, onSwitchSource, files.repair) { dialogs ->
            libraryPage?.let { page ->
                io.shenread.feature.bookshelf.library.LibraryScreen(
                    remote = page == "remote",
                    onBack = { libraryPage = null },
                    onRead = { onReadBook(BookId(it)) },
                )
                return@ShelfDialogsHost
            }
            if (backupPage) {
                ShelfBackupPage(
                    onBack = { backupPage = false },
                    onSendShelf = { shelfSender.sender.shelf() },
                    onBackup = files.backup,
                    onRestore = files.restore,
                    onReadingRestore = files.readingRestore,
                    onBatchSource = files.batchSource,
                    onPendingSource = files.pendingSource,
                )
                return@ShelfDialogsHost
            }
            val root = LocalRootNavigation.current
            DisposableEffect(choosing, openedGroup, root) {
                root?.overlay = if (choosing && openedGroup <= 0) ({ ShelfBatchBar(viewModel, dialogs) }) else null
                onDispose { root?.overlay = null }
            }
            Scaffold(
                modifier = modifier.blur(if (openedGroup > 0 && !dragState.folderExited) 12.dp else 0.dp),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                ),
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    ShelfHeader(
                        viewModel,
                        files.import,
                        pager.currentPage + pager.currentPageOffsetFraction,
                        { page -> scope.launch { pager.animateScrollToPage(page) } },
                    ) {
                        ShelfMoreMenu(
                            onSource = onSourceClick,
                            onDownloads = onDownloadsClick,
                            onSearch = onSearchClick,
                            onRefresh = { viewModel.refreshBooks() },
                            onSelect = { viewModel.setSelectionMode(true) },
                            onBackupPage = { backupPage = true },
                            onAddUrl = { libraryPage = "url" },
                            onRemoteLibrary = { libraryPage = "remote" },
                            onCleanup = viewModel::prepareDuplicateCleanup,
                            onSettings = { shelfSettingsOpen = true },
                        )
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    ShelfPager(
                        pager,
                        choosing,
                        viewModel,
                        onSearchClick,
                        files.import,
                        onReadBook,
                        dialogs.more,
                        onRequestUnlock = { unlockDialog = true },
                    )
                    if (choosing &&
                        root == null && openedGroup <= 0
                    ) {
                        Box(Modifier.align(Alignment.BottomCenter)) { ShelfBatchBar(viewModel, dialogs) }
                    }
                }
            }
        }
    }
    if (shelfSettingsOpen) ShelfSettingsSheet(viewModel) { shelfSettingsOpen = false }
    if (unlockDialog) {
        val settings by viewModel.privacySettings.collectAsStateWithLifecycle()
        PrivacyUnlockDialog(
            biometricAvailable = biometricAvailable,
            biometricEnabled = settings.biometricEnabled,
            onPassword = viewModel::unlockPrivateContent,
            onBiometric = {
                onBiometricRequest(true) {
                    scope.launch {
                        viewModel.unlockPrivateContentWithBiometric()
                        unlockDialog = false
                    }
                }
            },
            onDismiss = { unlockDialog = false },
        )
    }
}

@Composable
private fun ShelfGroupMessage(viewModel: BookshelfViewModel) {
    val message by viewModel.groupMessage.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(message) {
        message?.let {
            android.widget.Toast.makeText(
                context,
                it.removePrefix("操作失败，请重试："),
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            viewModel.clearGroupMessage()
        }
    }
}

@Composable
private fun ShelfPager(
    pager: PagerState,
    choosing: Boolean,
    viewModel: BookshelfViewModel,
    onFind: () -> Unit,
    onImport: () -> Unit,
    onRead: (BookId) -> Unit,
    onMore: (BookSummary, androidx.compose.ui.unit.IntRect) -> Unit,
    onRequestUnlock: () -> Unit,
) {
    val positions = rememberSaveableStateHolder()
    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxSize().testTag("shelf-pager"),
        userScrollEnabled = !choosing,
        beyondViewportPageCount = 1,
    ) { page ->
        positions.SaveableStateProvider(if (page == 1) "history" else "shelf") {
            ShelfBody(page == 1, choosing, viewModel, onFind, onImport, onRead, onMore, onRequestUnlock)
        }
    }
}

@Composable
private fun ShelfBody(
    history: Boolean,
    choosing: Boolean,
    viewModel: BookshelfViewModel,
    onFind: () -> Unit,
    onImport: () -> Unit,
    onRead: (BookId) -> Unit,
    onMore: (BookSummary, androidx.compose.ui.unit.IntRect) -> Unit,
    onRequestUnlock: () -> Unit,
) {
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val unlocked by viewModel.privacyUnlocked.collectAsStateWithLifecycle()
    val hasPrivateTargets by viewModel.hasPrivateTargets.collectAsStateWithLifecycle()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val latestUnlock by rememberUpdatedState(onRequestUnlock)
    val connection = remember(choosing, unlocked, hasPrivateTargets, density) {
        object : NestedScrollConnection {
            var distance = 0f
            var triggered = false

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (hasPrivateTargets && !choosing && !unlocked &&
                    source == NestedScrollSource.UserInput && available.y > 0f
                ) {
                    distance += available.y
                    if (!triggered && distance >= with(density) { 180.dp.toPx() }) {
                        triggered = true
                        distance = 0f
                        latestUnlock()
                    }
                } else if (available.y <= 0f || source != NestedScrollSource.UserInput) {
                    distance = 0f
                    triggered = false
                }
                return Offset.Zero
            }
        }
    }
    Box(Modifier.fillMaxSize().nestedScroll(connection)) {
        ShelfResults(viewModel, history, onFind, onImport, onRead, onMore)
        ShelfRefreshStatus(refreshing, viewModel::cancelRefresh)
    }
}

@Composable
internal fun ShelfRefreshStatus(refreshing: String?, onCancel: () -> Unit) {
    refreshing?.let {
        Surface(Modifier.fillMaxWidth().testTag("shelf-refresh-status")) {
            Column {
                ShenLinearProgress(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        it,
                        Modifier.weight(1f).padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                    TextButton(onClick = onCancel) { Text("取消更新") }
                }
            }
        }
    }
}

@Composable
internal fun ShelfEmpty(query: String, filter: BookshelfFilter, group: Long, onFind: () -> Unit, onImport: () -> Unit) {
    val message = when {
        query.isNotBlank() -> "没有找到匹配的书籍，试试其他书名、作者或标签"
        filter == BookshelfFilter.ARCHIVED -> "没有已移出的书籍"
        filter != BookshelfFilter.ALL -> "没有符合当前筛选条件的书籍"
        group != 0L -> "这个分组还没有书，可在其他分组选择书籍后移入"
        else -> "书架还是空的，去找书或导入本地图书 吧"
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) { EmptyContent(message = message) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            TextButton(onClick = onFind) { Text("去找书") }
            TextButton(onClick = onImport) { Text("导入本地图书") }
        }
    }
}

@Composable
private fun ShelfError(message: String, retry: () -> Unit) {
    Column(Modifier.padding(24.dp)) {
        Text(message)
        TextButton(onClick = retry) { Text("重试") }
    }
}

@Composable
private fun ShelfResults(
    viewModel: BookshelfViewModel,
    history: Boolean,
    onFind: () -> Unit,
    onImport: () -> Unit,
    onRead: (BookId) -> Unit,
    onMore: (BookSummary, androidx.compose.ui.unit.IntRect) -> Unit,
) {
    val pageState = if (history) viewModel.historyPageState else viewModel.shelfPageState
    val state by pageState.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val selection by viewModel.selection.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val choosing by viewModel.selectionMode.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val query by viewModel.query.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val filter by viewModel.filter.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val listMode by viewModel.listMode.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val density by viewModel.density.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val titleLines by viewModel.titleLines.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val showAuthor by viewModel.showAuthor.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val showDetails by viewModel.showDetails.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val showMainBadge by viewModel.showMainBadge.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val downloads by viewModel.downloads.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val updatingBooks by viewModel.updatingBooks.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val sessionStats by viewModel.historySessionStats.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    val group by viewModel.selectedGroup.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.RESUMED,
    )
    when (val current = state) {
        BookshelfUiState.Loading -> LoadingContent()

        BookshelfUiState.Empty -> if (history) {
            EmptyContent("还没有符合条件的阅读记录")
        } else {
            ShelfEmptyFolders(viewModel, query, filter, group, onFind, onImport, onRead, onMore)
        }

        is BookshelfUiState.Error -> ShelfError(current.message, viewModel::retryLoading)

        is BookshelfUiState.Success -> if (history) {
            ShelfHistory(
                current.books,
                choosing,
                selection,
                downloads,
                sessionStats,
                viewModel::showReadingSessions,
                { if (choosing) viewModel.toggleSelection(it) else onRead(it) },
                viewModel::toggleSelection,
                onMore,
                viewModel::selectBook,
                compact = density == io.shenread.core.model.book.ShelfDensity.COMPACT,
                titleLines = titleLines,
                showAuthor = showAuthor,
                showDetails = showDetails,
                showMainBadge = showMainBadge,
                updatingBooks = updatingBooks,
            )
        } else {
            ShelfFolders(
                viewModel,
                current.books,
                listMode,
                choosing,
                selection,
                downloads,
                onRead,
                onMore,
                density,
                titleLines,
                showAuthor,
                showDetails,
                showMainBadge,
                updatingBooks,
            )
        }
    }
}
