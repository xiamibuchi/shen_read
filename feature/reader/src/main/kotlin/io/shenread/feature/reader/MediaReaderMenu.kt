package io.shenread.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.ChapterBody
import io.shenread.feature.reader.media.PlaybackViewModel

/** Playback actions stay separate from text appearance, annotations and book export. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun MediaReaderMenu(
    body: ChapterBody.Media,
    book: Book?,
    visible: Boolean,
    onDismiss: () -> Unit,
    onInfo: () -> Unit,
    onSwitchSource: () -> Unit,
    onRefresh: () -> Unit,
    onDownloads: () -> Unit,
    onDownload: (Int) -> Unit,
    onBookmark: () -> Unit,
) {
    var chooseQuality by remember { mutableStateOf(false) }
    val orientation = LocalReaderOrientation.current
    if (visible) {
        EdgeToEdgeSheet(onDismissRequest = onDismiss) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("media-more-menu")) {
                val model: PlaybackViewModel = hiltViewModel()
                val playback by model.media.collectAsStateWithLifecycle()
                val id = book?.id?.value
                if (id != null && playback.contentId == id) {
                    MediaBackgroundButton(playback, enabled = playback.error == null, command = {
                        model.mediaCommand(id, it)
                        onDismiss()
                    }, modifier = Modifier.padding(horizontal = 12.dp))
                }
                orientation?.let { action ->
                    MediaMenuItem(if (action.landscape) "切换竖屏" else "切换横屏") {
                        onDismiss()
                        action.toggle()
                    }
                }
                if (book?.isLocal != true) {
                    MediaMenuItem("下载本集") {
                        onDismiss()
                        if (body.video) chooseQuality = true else onDownload(0)
                    }
                }
                MediaMenuItem("下载管理") {
                    onDismiss()
                    onDownloads()
                }
                MediaMenuItem("添加时间书签") {
                    onDismiss()
                    onBookmark()
                }
                HorizontalDivider()
                MediaSourceActions(body.video, book, onDismiss, onInfo, onSwitchSource, onRefresh)
            }
        }
    }
    if (chooseQuality) {
        MediaDownloadQualityDialog(
            onDismiss = { chooseQuality = false },
            onDownload = { quality ->
                chooseQuality = false
                onDownload(quality)
            },
        )
    }
}

@Composable
private fun MediaSourceActions(
    video: Boolean,
    book: Book?,
    onDismiss: () -> Unit,
    onInfo: () -> Unit,
    onSwitchSource: () -> Unit,
    onRefresh: () -> Unit,
) {
    MediaMenuItem(if (video) "视频信息" else "音频信息") {
        onDismiss()
        onInfo()
    }
    if (book != null && !book.isLocal) {
        MediaMenuItem(if (video) "切换片源" else "切换音源") {
            onDismiss()
            onSwitchSource()
        }
        MediaMenuItem("刷新选集") {
            onDismiss()
            onRefresh()
        }
    }
}

@Composable
private fun MediaMenuItem(label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Start)
    }
}

@Composable
internal fun MediaDownloadQualityDialog(onDismiss: () -> Unit, onDownload: (Int) -> Unit) {
    ShenDialog(
        onDismissRequest = onDismiss,
        title = { Text("下载清晰度") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("分段视频按所选上限保存，实际清晰度取决于片源；单文件直链保持原始清晰度。")
                VIDEO_DOWNLOAD_QUALITIES
                    .forEach { (height, label) ->
                        TextButton(onClick = { onDownload(height) }) { Text(label) }
                    }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回") } },
    )
}

private const val VIDEO_1080P = 1080
private const val VIDEO_720P = 720
private const val VIDEO_480P = 480
private val VIDEO_DOWNLOAD_QUALITIES = listOf(
    0 to "最高可用",
    VIDEO_1080P to "1080p 及以下",
    VIDEO_720P to "720p 及以下",
    VIDEO_480P to "480p 及以下",
)
