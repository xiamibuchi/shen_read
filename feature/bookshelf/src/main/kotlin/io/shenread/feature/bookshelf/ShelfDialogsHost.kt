package io.shenread.feature.bookshelf

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import io.shenread.core.ui.component.rememberBookExport

@Composable
internal fun ShelfDialogsHost(
    viewModel: BookshelfViewModel,
    onRead: (BookId) -> Unit,
    onDetail: (BookId) -> Unit,
    onSwitchSource: (BookId) -> Unit,
    onRepair: (BookId) -> Unit = {},
    content: @Composable (ShelfDialogActions) -> Unit,
) {
    val sender: ShelfSendViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    var actionBook by remember { mutableStateOf<BookSummary?>(null) }
    var backupBook by remember { mutableStateOf<BookId?>(null) }
    var backupRequest by remember { mutableIntStateOf(0) }
    var archiveIds by remember { mutableStateOf<List<BookId>>(emptyList()) }
    var deleteIds by remember { mutableStateOf<List<BookId>>(emptyList()) }
    var removeHistoryIds by remember { mutableStateOf<List<BookId>>(emptyList()) }
    var clearIds by remember { mutableStateOf<List<BookId>>(emptyList()) }
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val actions = ShelfDialogActions(
        more = { book, _ -> actionBook = if (actionBook?.id == book.id) null else book },
        delete = { if (viewModel.history.value) removeHistoryIds = it else deleteIds = it },
        archive = { archiveIds = it },
        clearDownloads = { clearIds = it },
        send = sender::open,
    )
    CompositionLocalProvider(LocalShelfDialogs provides actions) { content(actions) }
    actionBook?.let { book ->
        ShelfBookActions(
            book,
            downloads[book.id]?.downloadState in setOf(
                io.shenread.core.model.book.ShelfDownloadState.WAITING,
                io.shenread.core.model.book.ShelfDownloadState.RUNNING,
                io.shenread.core.model.book.ShelfDownloadState.PAUSED,
            ),
            onDismiss = { actionBook = null }, onRead = { onRead(book.id) }, onDetail = { onDetail(book.id) },
            onSwitchSource = { onSwitchSource(book.id) },
            onRepair = { onRepair(book.id) },
            onPin = { viewModel.manage(listOf(book.id), ShelfAction.PIN, !book.pinned) },
            onFinish = { viewModel.manage(listOf(book.id), ShelfAction.FINISH, !book.finished) },
            onTogglePrivate = { viewModel.setBookPrivate(book.id, !book.isPrivate) },
            onRefresh = { viewModel.refreshBooks(listOf(book.id)) },
            onDownload = { viewModel.downloadBooks(listOf(book.id)) },
            onCancelDownload = { viewModel.cancelDownload(book.id) }, onArchive = { archiveIds = listOf(book.id) },
            onRestore = { viewModel.manage(listOf(book.id), ShelfAction.ARCHIVE, false) },
            onDelete = { actions.delete(listOf(book.id)) }, onClearDownloads = { clearIds = listOf(book.id) },
            history = viewModel.history.value,
            onSend = { sender.open(listOf(book.id)) },
            onBackup = {
                backupBook = book.id
                backupRequest++
            },
        )
    }
    backupBook?.let { id ->
        val open = rememberBookExport(id, viewModel.exports, backupOnly = true)
        LaunchedEffect(id, backupRequest) { open() }
    }
    if (archiveIds.isNotEmpty()) {
        ShelfArchiveDialog(archiveIds.size, { archiveIds = emptyList() }, {
            viewModel.manage(archiveIds, ShelfAction.ARCHIVE)
            archiveIds = emptyList()
        })
    }
    if (deleteIds.isNotEmpty()) {
        ShelfDeleteDialog(deleteIds.size, { deleteIds = emptyList() }, {
            viewModel.deleteBooks(deleteIds)
            deleteIds = emptyList()
        }, groups = viewModel.selectedFolders.value.size)
    }
    if (removeHistoryIds.isNotEmpty()) {
        ShelfRemoveHistoryDialog(removeHistoryIds.size, { removeHistoryIds = emptyList() }) { clearLocalCache ->
            viewModel.removeFromReadingHistory(removeHistoryIds, clearLocalCache)
            removeHistoryIds = emptyList()
        }
    }
    if (clearIds.isNotEmpty()) {
        ShelfClearDialog(clearIds.size, { clearIds = emptyList() }, {
            viewModel.clearDownloads(clearIds)
            clearIds = emptyList()
        })
    }
    ShelfSendDialog(sender)
}
