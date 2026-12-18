package io.shenread.feature.bookinfo

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.data.repository.CoverCrop
import io.shenread.core.data.repository.CoverPreview
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.OutlinedButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.designsystem.component.Slider
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun BookCoverActions(book: Book, controller: BookCoverController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { controller.select(it.toString()) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("封面", style = MaterialTheme.typography.titleMedium)
        Text("封面独立保存，不修改图书原件。", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { picker.launch(arrayOf("image/*")) }, enabled = !state.busy) { Text("更换封面") }
            if (book.customCoverUrl != null) {
                TextButton(onClick = controller::reset, enabled = !state.busy) {
                    Text("恢复默认封面")
                }
            }
        }
        if (state.preview == null) state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    val preview = state.preview
    if (preview != null) {
        CoverEditor(preview, state.busy, state.error, controller::save, controller::dismiss)
    } else if (state.busy) {
        ShenDialog(
            onDismissRequest = {},
            title = { Text("正在处理封面") },
            text = { ShenLinearProgress(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
}

@Composable
private fun CoverEditor(
    preview: CoverPreview,
    busy: Boolean,
    error: String?,
    save: (CoverCrop) -> Unit,
    dismiss: () -> Unit,
) {
    var zoom by rememberSaveable(preview.token) { mutableFloatStateOf(1f) }
    var x by rememberSaveable(preview.token) { mutableFloatStateOf(.5f) }
    var y by rememberSaveable(preview.token) { mutableFloatStateOf(.5f) }
    val crop = CoverCrop(zoom, x, y)
    ShenDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("预览与裁剪封面") },
        text = {
            Column(
                Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                CoverCropPreview(preview, crop)
                Text("缩放")
                Slider(zoom, { zoom = it }, enabled = !busy, valueRange = 1f..CoverCrop.MAX_ZOOM)
                Text("水平位置")
                Slider(x, { x = it }, enabled = !busy)
                Text("垂直位置")
                Slider(y, { y = it }, enabled = !busy)
                io.shenread.core.designsystem.component.StableLinearProgress(busy)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { save(crop) }, enabled = !busy, modifier = Modifier.testTag("cover-save")) {
                Text("保存封面")
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun CoverCropPreview(preview: CoverPreview, crop: CoverCrop) {
    val bitmap by produceState<android.graphics.Bitmap?>(null, preview.token) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(preview.path) }
    }
    Box(Modifier.fillMaxWidth().height(180.dp)) {
        bitmap?.let { image ->
            val rendered = remember(image) { image.asImageBitmap() }
            Canvas(Modifier.height(180.dp).aspectRatio(CoverCrop.RATIO)) {
                val bounds = crop.bounds(image.width, image.height)
                drawImage(
                    rendered,
                    srcOffset = IntOffset(bounds.left, bounds.top),
                    srcSize = IntSize(bounds.width(), bounds.height()),
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                )
            }
        }
    }
}
