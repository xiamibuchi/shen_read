package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.shenread.core.designsystem.component.ShenCircularProgress
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.epub.EpubNoteSurface
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.settings.ReaderSettings

private const val NOTE_HEIGHT_FRACTION = .8f

@Composable
internal fun EpubNoteDialog(session: EpubSession, settings: ReaderSettings) {
    val note by session.note.collectAsState()
    val current = note ?: return
    var linkError by remember(current.id) { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = session::dismissNote, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(16.dp).widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(NOTE_HEIGHT_FRACTION)
                .testTag("epub-note-dialog"),
            shape = MaterialTheme.shapes.large,
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (current.canGoBack) TextButton(onClick = session::previousNote) { Text("返回注释") }
                    Text(current.title, Modifier.weight(1f), maxLines = 1)
                    TextButton(onClick = session::dismissNote, modifier = Modifier.testTag("epub-note-close")) {
                        Text("关闭")
                    }
                }
                HorizontalDivider()
                when {
                    current.loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ShenCircularProgress()
                    }

                    current.error != null -> Text(current.error.orEmpty(), Modifier.padding(16.dp))

                    else -> EpubNoteSurface(session, current, settings, Modifier.weight(1f).fillMaxWidth()) {
                        linkError =
                            it
                    }
                }
                linkError?.let { Text(it, Modifier.padding(16.dp)) }
            }
        }
    }
}
