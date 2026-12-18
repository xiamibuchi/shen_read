package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.OutlinedTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Bookmark

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BookmarkSheet(
    bookmarks: List<Bookmark>,
    onJump: (Bookmark) -> Unit,
    onDelete: (Long) -> Unit,
    onEditNote: (Long, String?, (Boolean) -> Unit) -> Unit,
    title: String = "书签",
    onDismiss: () -> Unit,
) {
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editing = bookmarks.firstOrNull { it.id == editingId }
    io.shenread.core.designsystem.component.EdgeToEdgeSheet(onDismissRequest = onDismiss) {
        Text(title, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
        if (bookmarks.isEmpty()) Text("还没有书签，可在阅读菜单中标记当前位置", Modifier.padding(24.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp).navigationBarsPadding()) {
            items(bookmarks, key = { it.id }) { bookmark ->
                BookmarkRow(bookmark, { onJump(bookmark) }, { editingId = bookmark.id }, { onDelete(bookmark.id) })
                HorizontalDivider()
            }
        }
    }
    if (editing != null) {
        BookmarkNoteEditor(editing, { note, complete -> onEditNote(editing.id, note, complete) }) {
            if (editingId == editing.id) editingId = null
        }
    }
}

@Composable
private fun BookmarkRow(bookmark: Bookmark, jump: () -> Unit, edit: () -> Unit, remove: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = "跳到书签", onClick = jump).padding(vertical = 12.dp)) {
            Text(
                bookmark.chapterTitle.ifBlank { "第 ${bookmark.chapterIndex + 1} 章" },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(bookmark.positionLabel(), style = MaterialTheme.typography.labelSmall)
            bookmark.excerpt()?.let {
                Text(it, Modifier.padding(top = 6.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            bookmark.note?.takeIf { it.isNotBlank() }?.let {
                Text(
                    "备注：$it",
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = edit) { Text(if (bookmark.note.isNullOrBlank()) "添加备注" else "编辑备注") }
            TextButton(onClick = remove) { Text("删除") }
        }
    }
}

@Composable
internal fun BookmarkNoteEditor(bookmark: Bookmark, save: (String?, (Boolean) -> Unit) -> Unit, dismiss: () -> Unit) {
    var text by rememberSaveable(bookmark.id) { mutableStateOf(bookmark.note.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val tooLong = text.trim().length > Bookmark.MAX_NOTE_LENGTH
    ShenDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text("书签备注") },
        text = {
            Column {
                Text(bookmark.chapterTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !saving,
                    label = { Text("备注") },
                    minLines = 3,
                    maxLines = 8,
                    isError = tooLong,
                    supportingText = { Text("${text.trim().length}／${Bookmark.MAX_NOTE_LENGTH}") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (failed) Text("备注未保存，内容已保留，请重试", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { text = "" }, enabled = !saving && text.isNotEmpty()) { Text("清空备注") }
            }
        },
        confirmButton = {
            Button(onClick = {
                saving = true
                failed = false
                save(text.trim().takeIf { it.isNotEmpty() }) { success ->
                    saving = false
                    if (success) dismiss() else failed = true
                }
            }, enabled = !tooLong && !saving) {
                Text(if (saving) "正在保存" else "保存")
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("取消") } },
    )
}
