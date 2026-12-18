package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Highlight

@Composable
internal fun ColumnScope.ReaderHighlights(
    highlights: List<Highlight>,
    jump: (Highlight) -> Unit,
    remove: (Long) -> Unit,
    editNote: (Long, String?, (Boolean) -> Unit) -> Unit,
) {
    var editing by remember { mutableStateOf<Long?>(null) }
    highlights.firstOrNull { it.id == editing }?.let { mark ->
        HighlightEditor(
            mark.locator?.epub?.highlight ?: mark.locator?.quote.orEmpty(),
            mark.note,
            save = { note, saved -> editNote(mark.id, note, saved) },
            dismiss = { editing = null },
            delete = {
                remove(mark.id)
                editing = null
            },
        )
    }
    if (highlights.isEmpty()) {
        Text("暂无标注，长按选中文字后点击“标注”即可保存", Modifier.padding(24.dp))
    } else {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("reader-highlights-list")) {
            items(highlights, key = { it.id }) { mark ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(
                        Modifier.weight(1f).testTag("reader-highlight-${mark.id}").clickable {
                            jump(mark)
                        }.padding(vertical = 16.dp),
                    ) {
                        Text(
                            mark.locator?.chapterTitle ?: "第 ${mark.chapterIndex + 1} 章",
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Text(
                            mark.locator?.epub?.highlight ?: mark.locator?.quote.orEmpty(),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        mark.note?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                it,
                                Modifier.padding(top = 8.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        TextButton(onClick = {
                            editing = mark.id
                        }) { Text(if (mark.note.isNullOrBlank()) "写想法" else "编辑想法") }
                    }
                    ShenIconButton(onClick = {
                        remove(mark.id)
                    }, modifier = Modifier.testTag("reader-highlight-remove-${mark.id}")) {
                        ShenIcon(ShenIcon.CLOSE, "删除标注")
                    }
                }
            }
        }
    }
}
