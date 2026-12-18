package io.shenread.feature.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.epub.EpubSelection
import io.shenread.core.epub.EpubSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
// Selection crosses the WebView/JSON boundary; cancellation is rethrown.
@Suppress("TooGenericExceptionCaught", "CognitiveComplexMethod")
internal fun EpubSelectionMenu(session: EpubSession, reader: EpubReaderViewModel, editable: Boolean) {
    val selected by session.selection.collectAsStateWithLifecycle()
    val storedMarks by reader.highlights.collectAsStateWithLifecycle()
    val readerState by reader.state.collectAsStateWithLifecycle()
    val revision = (readerState as? EpubReaderState.Ready)?.original?.revision
    val marks = storedMarks.filter { it.locator?.revision == revision }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var lookupWord by remember(session, selected?.text) { mutableStateOf("") }
    var pendingMark by remember(session) { mutableStateOf<EpubSelection?>(null) }
    var translationText by remember(session) { mutableStateOf<String?>(null) }
    translationText?.let { ReaderSelectionTranslation(it) { translationText = null } }
    pendingMark?.let { selection ->
        val mark = selectedEpubAnnotation(marks, selection.location)
        HighlightEditor(
            mark?.locator?.epub?.highlight ?: selection.text,
            note = mark?.note,
            save = { note, saved ->
                if (mark ==
                    null
                ) {
                    reader.addHighlight(selection.location, note, saved)
                } else {
                    reader.updateHighlightNote(mark.id, note, saved)
                }
            },
            dismiss = { pendingMark = null },
            delete = mark?.let {
                {
                    reader.removeHighlight(it.id)
                    pendingMark = null
                }
            },
        )
    }
    selected?.let { current ->
        fun finish(action: (EpubSelection) -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    val fresh = session.currentTextSelection()
                    if (fresh != null) action(fresh)
                    session.clearTextSelection()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    android.widget.Toast.makeText(context, "读取选文失败，请重新选择", android.widget.Toast.LENGTH_SHORT).show()
                } finally {
                    busy = false
                }
            }
        }
        ReaderSelectionMenu(
            Rect(current.left, current.top, current.right, current.bottom),
            copy = {
                finish {
                    context.getSystemService(
                        ClipboardManager::class.java,
                    ).setPrimaryClip(ClipData.newPlainText("正文", it.text))
                }
            },
            selectAll = session::selectAllText,
            readAloud = { finish { reader.startReadAloud(it.location) } },
            markLabel = if (selectedEpubAnnotation(marks, current.location) == null) "标注" else "编辑标注",
            mark = { finish { pendingMark = it } },
            lookup = {
                lookupWord = if (lookupWord.isEmpty()) current.text.trim() else ""
                if (Log.isLoggable("EpubSelection", Log.DEBUG)) {
                    Log.d(
                        "EpubSelection",
                        if (lookupWord.isEmpty()) "lookup-panel-closed" else "lookup-panel-requested",
                    )
                }
            },
            closeLookup = { lookupWord = "" },
            lookupContent = if (lookupWord.isNotEmpty()) {
                val selectedWord = lookupWord
                { host ->
                    DictionaryPanel(
                        selectedWord,
                        { lookupWord = "" },
                        host,
                        onTranslate = { finish { translationText = it.text.trim().takeIf(String::isNotEmpty) } },
                    ) { word ->
                        session.clearTextSelection()
                        reader.updateBookSearch(io.shenread.core.model.book.BookSearchQuery(text = word))
                        reader.openBookSearch()
                    }
                }
            } else {
                null
            },
            share = { finish { shareSelectedText(context, it.text) } },
            dismiss = session::clearTextSelection,
            edit = ({ finish { reader.editSelection(it.location) } }).takeIf { editable },
            nativeSelection = true,
        )
    }
}
