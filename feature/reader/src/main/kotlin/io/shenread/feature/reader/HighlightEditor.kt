package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import io.shenread.core.designsystem.component.OutlinedTextField
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Bookmark

/** Keep the excerpt separate from the reader's own thoughts, including when saving fails. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HighlightEditor(
    quote: String,
    note: String? = null,
    save: (String?, (Boolean) -> Unit) -> Unit,
    dismiss: () -> Unit,
    delete: (() -> Unit)? = null,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val close = {
        keyboard?.hide()
        dismiss()
    }
    var text by rememberSaveable { mutableStateOf(note.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val tooLong = text.trim().length > Bookmark.MAX_NOTE_LENGTH
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !saving },
    )
    EdgeToEdgeSheet(onDismissRequest = { if (!saving) close() }, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().testTag("highlight-editor").imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (delete == null) "标注" else "编辑标注", style = MaterialTheme.typography.titleLarge)
            Text(
                quote,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HighlightNoteInput(
                text,
                enabled = !saving,
                onChange = { text = it },
                onDelete = delete?.let { remove ->
                    {
                        keyboard?.hide()
                        remove()
                    }
                },
            )
            if (failed) Text("标注未保存，内容已保留，请重试", color = MaterialTheme.colorScheme.error)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                TextButton(enabled = !saving, onClick = close) { Text("取消") }
                Button(
                    compact = true,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    enabled = !saving && !tooLong,
                    onClick = {
                        saving = true
                        failed = false
                        save(text.trim().takeIf(String::isNotEmpty)) { success ->
                            saving = false
                            if (success) close() else failed = true
                        }
                    },
                ) { Text(if (saving) "正在保存" else "保存标注") }
            }
        }
    }
}

@Composable
private fun HighlightNoteInput(text: String, enabled: Boolean, onChange: (String) -> Unit, onDelete: (() -> Unit)?) {
    val length = text.trim().length
    val tooLong = length > Bookmark.MAX_NOTE_LENGTH
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = onChange,
            enabled = enabled,
            placeholder = { Text("写下想法（可选）") },
            minLines = 3,
            maxLines = 7,
            isError = tooLong,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            onDelete?.let {
                TextButton(
                    onClick = it,
                    enabled = enabled,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 1.dp),
                    contentPadding = PaddingValues(0.dp),
                ) { Text("删除标注", color = MaterialTheme.colorScheme.error) }
            }
            Text(
                "$length／${Bookmark.MAX_NOTE_LENGTH}",
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.bodySmall,
                color = if (tooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
