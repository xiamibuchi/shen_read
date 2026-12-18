package io.shenread.feature.reader

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.shenread.core.model.book.BookChapter

/** Source access flags describe the chapter; purchasing remains on the source website. */
@Composable
internal fun SourceChapterDirectoryRow(chapter: BookChapter, selected: Boolean, onJump: () -> Unit) {
    if (chapter.isVolume) {
        Text(
            chapter.title,
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp).semantics {
                heading()
            },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val details = listOfNotNull(
        when {
            chapter.isPay -> "已购"
            chapter.isVip -> "VIP"
            else -> null
        },
        chapter.updateTime?.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    ReaderDirectoryRow(chapter.title, selected, details, action = onJump)
}
