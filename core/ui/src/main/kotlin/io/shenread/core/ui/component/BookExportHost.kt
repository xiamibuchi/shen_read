package io.shenread.core.ui.component

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import io.shenread.core.contracts.repository.BookExportRepository
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private class CreateBookExport : ActivityResultContract<BookExportOption, String?>() {
    override fun createIntent(context: Context, input: BookExportOption) = Intent(Intent.ACTION_CREATE_DOCUMENT)
        .addCategory(Intent.CATEGORY_OPENABLE).setType(input.mimeType).putExtra(Intent.EXTRA_TITLE, input.fileName)

    override fun parseResult(resultCode: Int, intent: Intent?): String? = intent?.data?.toString().takeIf {
        resultCode ==
            Activity.RESULT_OK
    }
}

private class BookExportController(
    private val bookId: BookId,
    private val repository: BookExportRepository?,
    private val scope: CoroutineScope,
    private val backupOnly: Boolean,
    private val includeBackups: Boolean,
) {
    var shown by mutableStateOf(false)
    var info by mutableStateOf<BookExportInfo?>(null)
    var busy by mutableStateOf(false)
    var status by mutableStateOf<String?>(null)
    private var job: Job? = null

    fun open() {
        if (repository == null || busy) return
        info = null
        status = null
        shown = true
        work("读取导出选项失败") {
            val available = repository.inspect(bookId)
            info = if (backupOnly) {
                available.copy(
                    options = available.options.filter {
                        it.kind == BookExportKind.READING_BACKUP || it.kind == BookExportKind.READING_DATA_BACKUP
                    },
                )
            } else if (!includeBackups) {
                available.copy(
                    options = available.options.filterNot {
                        it.kind == BookExportKind.READING_BACKUP || it.kind == BookExportKind.READING_DATA_BACKUP
                    },
                )
            } else {
                available
            }
        }
    }

    fun export(kind: BookExportKind, uri: String, flags: Int) {
        if (repository == null || busy) return
        shown = true
        work("导出失败") {
            repository.export(bookId, kind, uri, flags and 1 != 0, flags and 2 != 0) { status = it }
            status = "导出完成"
        }
    }

    @Suppress("TooGenericExceptionCaught") // UI boundary; cancellation is propagated.
    private fun work(failure: String, action: suspend () -> Unit) {
        busy = true
        job = scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                status = failure + "：" + (error.message ?: "请重新选择文件后重试")
            } finally {
                busy = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        status = "导出已取消"
    }

    fun dismiss() {
        cancel()
        shown = false
    }
}

/** SAF owns destination selection; format work stays behind the application contract. */
@Composable
fun rememberBookExport(
    bookId: BookId,
    repository: BookExportRepository?,
    backupOnly: Boolean = false,
    includeBackups: Boolean = true,
    correctedExport: CorrectedBookExport? = null,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val controller =
        remember(bookId, repository, backupOnly, includeBackups) {
            BookExportController(bookId, repository, scope, backupOnly, includeBackups)
        }
    var pendingKind by rememberSaveable(bookId.value) { mutableStateOf<String?>(null) }
    var pendingFlags by rememberSaveable(bookId.value) { mutableIntStateOf(0) }
    val destination = rememberLauncherForActivityResult(CreateBookExport()) { uri ->
        val kind = BookExportKind.entries.find { it.name == pendingKind }
        pendingKind = null
        if (uri != null && kind != null) controller.export(kind, uri, pendingFlags)
    }
    if (controller.shown) {
        val available = controller.info
        if (available == null) {
            ExportLoadingDialog(controller.busy, controller.status, controller::dismiss)
        } else {
            BookExportSheet(
                available,
                controller.busy,
                controller.status,
                onExport = { kind, replacements, partial ->
                    available.options.find { it.kind == kind }?.let { option ->
                        pendingKind = kind.name
                        pendingFlags = (if (replacements) 1 else 0) + (if (partial) 2 else 0)
                        destination.launch(option)
                    }
                },
                onCancel = controller::cancel,
                onDismiss = controller::dismiss,
                correctedExport = correctedExport?.let { corrected ->
                    corrected.copy(launch = {
                        controller.dismiss()
                        corrected.launch()
                    })
                },
            )
        }
    }
    DisposableEffect(controller) { onDispose { controller.dismiss() } }
    return controller::open
}

@Composable
fun BookExportActions(bookId: BookId, repository: BookExportRepository?) {
    val open = rememberBookExport(bookId, repository)
    TextButton(onClick = open, enabled = repository != null) { Text("导出／阅读备份") }
}

@Composable
private fun ExportLoadingDialog(busy: Boolean, status: String?, close: () -> Unit) {
    ShenDialog(
        onDismissRequest = close,
        title = { Text("导出图书") },
        text = { if (busy) ShenCircularProgress() else Text(status ?: "暂无可用导出方式") },
        confirmButton = { TextButton(onClick = close) { Text(if (busy) "取消" else "关闭") } },
    )
}
