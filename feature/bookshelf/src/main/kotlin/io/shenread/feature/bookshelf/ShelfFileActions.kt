package io.shenread.feature.bookshelf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.Checkbox
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.LocalPublicationPreview

internal data class ShelfFileActions(
    val import: () -> Unit,
    val backup: () -> Unit,
    val restore: () -> Unit,
    val readingRestore: () -> Unit,
    val batchSource: () -> Unit,
    val pendingSource: () -> Unit,
    val repair: (io.shenread.core.model.book.BookId) -> Unit,
)

@Composable
internal fun rememberShelfFiles(
    viewModel: BookshelfViewModel,
    snackbar: SnackbarHostState,
    openBook: (io.shenread.core.model.book.BookId) -> Unit,
): ShelfFileActions {
    val state by viewModel.importState.collectAsStateWithLifecycle()
    val localImport = rememberLocalImport(viewModel)
    ReadingBackupRestoreProgress(viewModel)
    ShelfRestoreProgress(viewModel, openBook)
    val batchSource by viewModel.batchSourcePreview.collectAsStateWithLifecycle()
    val batchBusy by viewModel.batchSourceBusy.collectAsStateWithLifecycle()
    io.shenread.core.ui.component.BatchSourcePreviewDialog(
        batchSource,
        batchBusy,
        viewModel::selectBatchSource,
        viewModel::skipBatchSource,
        viewModel::retryBatchSource,
        { item, options -> viewModel.migrateBatchSource(item, options) },
        viewModel::closeBatchSourcePreview,
    )
    val readingRestore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.restoreReadingBackup(it.toString()) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        localImport.files(uris)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(localImport.folder)
    }
    val repair = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importLocal(listOf(it.toString())) }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let { viewModel.exportShelf(it.toString()) }
    }
    val exportWithLocal =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            uri?.let { viewModel.exportShelf(it.toString(), includeLocal = true) }
        }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.restoreShelf(it.toString()) }
    }
    var action by remember { mutableStateOf<String?>(null) }
    ShelfBackupNotice(action, { action = null }) { selected, includeLocal ->
        action = null
        if (selected == "备份书架清单") {
            if (includeLocal) {
                exportWithLocal.launch(
                    "shenread-bookshelf.zip",
                )
            } else {
                export.launch("shenread-bookshelf.json")
            }
        } else {
            restore.launch(arrayOf("application/json", "*/*"))
        }
    }
    val preview = state.preview
    if (preview is LocalPublicationPreview.Text) {
        io.shenread.core.ui.component.TextEncodingDialog(
            preview = preview.value,
            encoding = state.encoding,
            busy = state.busy,
            status = state.status,
            error = state.error,
            onEncoding = viewModel::selectEncoding,
            onConfirm = viewModel::confirmImport,
            onCancel = viewModel::cancelImport,
        )
    } else if (preview != null || state.busy) {
        PublicationImportDialog(state, viewModel)
    }
    LaunchedEffect(state) {
        if (state.preview == null && !state.busy) {
            state.error?.let {
                snackbar.showSnackbar(it)
                viewModel.onImportMessageShown()
            }
        }
    }
    return ShelfFileActions(
        {
            localImport.choose(
                { pick.launch(arrayOf("*/*")) },
                { pickFolder.launch(null) },
            )
        },
        { action = "备份书架清单" },
        { action = "恢复书架清单" },
        { readingRestore.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) },
        viewModel::prepareBatchSourcePreview,
        viewModel::preparePendingSourcePreview,
        { repair.launch(arrayOf("text/plain", "audio/*", "video/*", "*/*")) },
    )
}

@Composable
private fun ShelfRestoreProgress(
    viewModel: BookshelfViewModel,
    openBook: (io.shenread.core.model.book.BookId) -> Unit,
) {
    val busy by viewModel.shelfRestoreBusy.collectAsStateWithLifecycle()
    val plan by viewModel.shelfRestorePreview.collectAsStateWithLifecycle()
    if (plan != null) {
        io.shenread.core.ui.component.ShelfRestoreDialog(
            requireNotNull(plan),
            busy,
            viewModel::confirmShelfRestore,
            viewModel::cancelShelfRestore,
            openBook = openBook,
            pause = viewModel::pauseShelfRestore,
        )
    } else if (busy) {
        ShenDialog(
            onDismissRequest = viewModel::cancelShelfRestore,
            title = { Text("检查书架备份") },
            text = { ShenCircularProgress() },
            confirmButton = {
                TextButton(onClick = viewModel::cancelShelfRestore) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ReadingBackupRestoreProgress(viewModel: BookshelfViewModel) {
    val busy by viewModel.readingBackupBusy.collectAsStateWithLifecycle()
    val preview by viewModel.readingBackupPreview.collectAsStateWithLifecycle()
    preview?.let {
        io.shenread.core.ui.component.ReadingBackupRestoreDialog(
            it,
            busy,
            viewModel::confirmReadingBackupRestore,
            viewModel::cancelReadingBackupRestore,
            restoreExisting = viewModel::restoreExistingReadingData,
            restoreTarget = viewModel::restoreReadingDataTo,
            restoreSelected = viewModel::restoreSelectedReadingData,
        )
        return
    }
    if (!busy) return
    ShenDialog(
        onDismissRequest = viewModel::cancelReadingBackupRestore,
        title = { Text("恢复阅读备份") },
        text = { ShenCircularProgress() },
        confirmButton = {
            TextButton(onClick = viewModel::cancelReadingBackupRestore) { Text("取消恢复") }
        },
    )
}

@Composable
private fun ShelfBackupNotice(action: String?, onDismiss: () -> Unit, onChoose: (String, Boolean) -> Unit) {
    if (action == null) return
    var includeLocal by remember(action) { mutableStateOf(false) }
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text(action) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text("清单包含分组、置顶、标签和阅读位置，不含书源或网络书正文。恢复时保留已有阅读进度。")
                if (action == "备份书架清单") {
                    androidx.compose.foundation.layout.Row {
                        Checkbox(checked = includeLocal, onCheckedChange = { includeLocal = it })
                        Text("同时备份本地书籍及其阅读记录")
                    }
                    Text("勾选后会打包本地原件，备份文件可能较大；未勾选时须另行备份本地书籍。")
                } else {
                    Text("可选择书架清单或包含本地书籍的书架备份。已有本地书会保留。")
                }
            }
        },
        confirmButton = { Button(onClick = { onChoose(action, includeLocal) }) { Text("选择文件") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun PublicationImportDialog(
    state: io.shenread.core.domain.localbook.LocalImportState,
    viewModel: BookshelfViewModel,
) {
    val preview = state.preview
    ShenDialog(
        onDismissRequest = { if (!state.busy) viewModel.cancelImport() },
        title = { Text(preview.importTitle()) },
        text = {
            androidx.compose.foundation.layout.Column {
                if (preview is LocalPublicationPreview.Pages) {
                    Text(
                        buildString {
                            appendLine(preview.fileName)
                            appendLine("共 ${preview.pageCount} 页，按文件名自然排序")
                            appendLine()
                            append(preview.firstPages.joinToString("\n"))
                        },
                    )
                }
                if (state.busy) {
                    ShenCircularProgress()
                    Text(state.status ?: "正在处理")
                }
                if (preview is LocalPublicationPreview.Epub) {
                    Text(
                        """
                            |${preview.title}
                            |${preview.author}
                            |${preview.fileName}
                            |共 ${preview.resourceCount} 节，支持插图、目录和排版调整；保留原件
                        """.trimMargin(),
                    )
                }
                if (preview is LocalPublicationPreview.Pdf) {
                    Text("${preview.fileName}\n共 ${preview.pageCount} 页，保留原版面；支持缩放和续读。")
                }
                if (preview is LocalPublicationPreview.Media) {
                    Text("${preview.title}\n${preview.fileName}\n保留本地原件，支持后台播放和续播。")
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (preview !=
                null
            ) {
                Button(onClick = viewModel::confirmImport, enabled = !state.busy) { Text("重试导入") }
            }
        },
        dismissButton = { TextButton(onClick = viewModel::cancelImport) { Text("取消") } },
    )
}

private fun LocalPublicationPreview?.importTitle(): String = when (this) {
    is LocalPublicationPreview.Pages -> "导入本地漫画"
    is LocalPublicationPreview.Pdf -> if (format == "azw4") "导入 AZW4" else "导入 PDF"
    is LocalPublicationPreview.Epub -> if (format == "mobi") "导入 MOBI" else "导入本地图书"
    is LocalPublicationPreview.Media -> if (video) "导入本地视频" else "导入本地音频"
    else -> "导入本地图书"
}
