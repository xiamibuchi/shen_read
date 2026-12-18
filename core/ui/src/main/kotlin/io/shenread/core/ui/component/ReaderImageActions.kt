@file:Suppress("LongMethod", "TooGenericExceptionCaught")

package io.shenread.core.ui.component

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.github.panpf.zoomimage.CoilZoomAsyncImage
import com.github.panpf.zoomimage.rememberCoilZoomState
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.ReaderImageInfo
import kotlinx.coroutines.*
import java.io.File

private data class PreparedReaderImage(val file: File, val info: ReaderImageInfo)

private suspend fun showReaderImageToast(context: Context, message: String) = withContext(Dispatchers.Main.immediate) {
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}

/** This dialog owns its own viewport and temporary file; no callback writes a reading locator. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderImageActions(
    identity: String,
    title: String = "书内图片",
    prepare: suspend (File) -> ReaderImageInfo,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var actions by rememberSaveable(identity) { mutableStateOf(false) }
    val toolbarVisible = rememberSaveable(identity) { mutableStateOf(true) }
    var retry by remember(identity) { mutableIntStateOf(0) }
    var busy by remember(identity) { mutableStateOf(false) }
    var status by remember(identity) { mutableStateOf<String?>(null) }
    val result by rememberPreparedReaderImage(identity, retry, prepare)
    val prepared = result?.getOrNull()
    val export =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument(prepared?.info?.mimeType ?: "image/*"),
        ) { uri ->
            if (uri != null && prepared != null) {
                scope.launch {
                    busy = true
                    try {
                        showReaderImageToast(context, writeReaderImage(context, prepared, uri))
                    } finally {
                        busy = false
                    }
                }
            }
        }
    fun save() {
        val image = prepared ?: return
        if (busy) return
        if (image.info.mimeType == "image/svg+xml") {
            export.launch(image.info.fileName)
            return
        }
        scope.launch {
            busy = true
            status = null
            try {
                showReaderImageToast(context, writeReaderImage(context, image))
            } finally {
                busy = false
            }
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        io.shenread.core.designsystem.component.CoverWindowAnimation(animateExit = false)
        Surface(Modifier.fillMaxSize().testTag("reader-image-viewer")) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                val controls = ReaderImageControls(toolbarVisible, onDismiss) { actions = true }
                UntranslatedImageContent(result, retry, title, controls, actions) { retry++ }
            }
        }
        if (actions) {
            EdgeToEdgeSheet(onDismissRequest = { actions = false }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("reader-image-menu")) {
                    TextButton(
                        onClick = {
                            prepared?.let {
                                status = shareReaderImage(context, it)
                            }
                        },
                        enabled = prepared != null && !busy,
                        modifier = Modifier.fillMaxWidth().testTag("reader-image-share"),
                    ) { Text("分享") }
                    TextButton(
                        onClick = ::save,
                        enabled = prepared != null && !busy,
                        modifier = Modifier.fillMaxWidth().testTag("reader-image-save"),
                    ) { Text("下载") }
                    ReaderImageStatus(result, busy, status) { retry++ }
                }
            }
        }
    }
}

private class ReaderImageControls(
    private val toolbarVisible: MutableState<Boolean>,
    val dismiss: () -> Unit,
    val actions: () -> Unit,
) {
    val visible: Boolean get() = toolbarVisible.value

    fun toggleToolbar() {
        toolbarVisible.value = !toolbarVisible.value
    }
}

@Composable
private fun UntranslatedImageContent(
    result: Result<PreparedReaderImage>?,
    retry: Int,
    title: String,
    controls: ReaderImageControls,
    actionsOpen: Boolean,
    reload: () -> Unit,
) {
    val image = result?.getOrNull()
    if (image != null) {
        ReaderImageContent(image, retry, title, reload, controls::toggleToolbar, controls.actions)
    }
    if (controls.visible || image == null) {
        ReaderImageToolbar(
            controls.dismiss,
            controls.actions.takeIf { image != null },
            footer = {
                if (!actionsOpen) ReaderImageStatus(result, false, null, reload)
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderImageToolbar(
    dismiss: () -> Unit,
    actions: (() -> Unit)?,
    footer: @Composable ColumnScope.() -> Unit = {},
    content: @Composable () -> Unit = {},
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        ReaderImageFloatingPanel(Modifier.testTag("reader-image-toolbar")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ReaderImageTool(ShenIcon.BACK, "关闭", dismiss, Modifier.testTag("reader-image-close"))
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) { content() }
                if (actions != null) ReaderImageTool(ShenIcon.MORE, "更多", actions)
            }
            footer()
        }
    }
}

private fun shareReaderImage(context: Context, image: PreparedReaderImage): String? = try {
    val uri = FileProvider.getUriForFile(
        context,
        context.packageName + ".download-files",
        image.file,
        image.info.fileName,
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = image.info.mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(image.info.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "分享图片"))
    null
} catch (error: Exception) {
    "分享失败：" + (error.message ?: "请重试")
}

private suspend fun writeReaderImage(context: Context, image: PreparedReaderImage, destination: Uri? = null): String =
    try {
        if (destination == null) {
            saveReaderImage(context, image.file, image.info)
            "已保存到相册 Pictures/ShenRead"
        } else {
            withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(destination)).use { output ->
                    image.file.inputStream().use { copyReaderImage(it, output) }
                }
            }
            "图片原文件已保存"
        }
    } catch (error: Exception) {
        if (destination != null) {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { context.contentResolver.delete(destination, null, null) }
            }
        }
        if (error is CancellationException) throw error
        "保存失败：" + (error.message ?: "请检查可用空间或选择其他位置后重试")
    }

@Composable
private fun rememberPreparedReaderImage(
    identity: String,
    retry: Int,
    prepare: suspend (File) -> ReaderImageInfo,
): State<Result<PreparedReaderImage>?> {
    val context = LocalContext.current
    val loader by rememberUpdatedState(prepare)
    return produceState<Result<PreparedReaderImage>?>(null, identity, retry) {
        value = null
        var file: File? = null
        try {
            val prepared = withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "reader-images").apply { mkdirs() }
                val target = File.createTempFile("reader-image-", ".tmp", directory).also { file = it }
                val info = loader(target)
                require(target.length() in 1..MAX_IMAGE_BYTES) { "图片内容为空或过大，请重试" }
                PreparedReaderImage(target, info.copy(fileName = safeReaderImageName(info.fileName, info.mimeType)))
            }
            value = Result.success(prepared)
            awaitCancellation()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            value = Result.failure(error)
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { file?.delete() }
        }
    }
}

@Composable
private fun ReaderImageContent(
    image: PreparedReaderImage,
    retry: Int,
    title: String,
    onRetry: () -> Unit,
    toggleToolbar: () -> Unit,
    onActions: () -> Unit,
) {
    val context = LocalContext.current
    var failed by remember(image, retry) { mutableStateOf(false) }
    var loaded by remember(image, retry) { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        key(image, retry) {
            val zoomState = rememberCoilZoomState()
            LaunchedEffect(zoomState) { zoomState.zoomable.setThreeStepScale(false) }
            CoilZoomAsyncImage(
                model = remember(image) {
                    ImageRequest.Builder(context).data(image.file).memoryCachePolicy(CachePolicy.DISABLED).build()
                },
                contentDescription = title,
                zoomState = zoomState,
                modifier = Modifier.fillMaxSize().testTag("reader-image-zoom"),
                onError = { failed = true },
                onSuccess = { loaded = true },
                onTap = { if (loaded) toggleToolbar() },
                onLongPress = { onActions() },
            )
        }
        if (loaded) Spacer(Modifier.size(1.dp).testTag("reader-image-ready"))
        if (failed) TextButton(onClick = onRetry) { Text("图片显示失败，点击重试") }
    }
}

@Composable
private fun ReaderImageStatus(result: Result<PreparedReaderImage>?, busy: Boolean, status: String?, retry: () -> Unit) {
    if (result == null || busy) ShenCircularProgress(Modifier.size(24.dp))
    result?.exceptionOrNull()?.let {
        Text(it.message ?: "图片读取失败，请重试")
        TextButton(onClick = retry, enabled = !busy) { Text("重试") }
    }
    status?.let { Text(it, Modifier.padding(8.dp).testTag("reader-image-status")) }
}

private const val MAX_IMAGE_BYTES = 128L * 1024 * 1024
