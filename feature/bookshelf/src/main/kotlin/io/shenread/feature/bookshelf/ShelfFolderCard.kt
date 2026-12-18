package io.shenread.feature.bookshelf

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.TriStateCheckbox
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover

@Composable
internal fun ShelfFolderCard(
    entry: ShelfEntry,
    listMode: Boolean,
    choosing: Boolean,
    selected: Boolean,
    onOpen: () -> Unit,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    hideSelection: Boolean = false,
    partiallySelected: Boolean = false,
    titleHeight: Dp = 0.dp,
) {
    val click = modifier.testTag("shelf-folder:${entry.group!!.id}")
        .clickable(onClickLabel = "打开分组", onClick = onOpen)
    val cover: @Composable (Modifier) -> Unit = { size ->
        Box(size.aspectRatio(BOOK_COVER_ASPECT_RATIO).background(MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxSize().padding(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                entry.members.take(4).chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { book ->
                            BookCover(
                                name = book.name,
                                coverUrl = book.effectiveCoverUrl,
                                modifier = Modifier.weight(1f).aspectRatio(BOOK_COVER_ASPECT_RATIO),
                                bookId = book.id,
                                type = book.type,
                                origin = book.origin,
                                fileName = book.fileName,
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            if (entry.pinned) {
                Text(
                    "置顶",
                    Modifier.align(Alignment.TopStart).background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(4.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            if (choosing && !hideSelection) {
                TriStateCheckbox(
                    when {
                        selected -> ToggleableState.On
                        partiallySelected -> ToggleableState.Indeterminate
                        else -> ToggleableState.Off
                    },
                    onSelect,
                    Modifier.align(Alignment.BottomEnd).size(48.dp)
                        .semantics { contentDescription = "选择分组${entry.group.name}" },
                )
            }
        }
    }
    val label: @Composable () -> Unit = {
        Text(
            entry.group.name,
            modifier = Modifier.heightIn(min = titleHeight),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (listMode) {
            Text(
                entry.members.joinToString(" · ") { it.name },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "共 ${entry.members.size} 本",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (listMode) {
        Row(
            click.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(Modifier.width(80.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) { label() }
        }
    } else {
        Column(click.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            cover(Modifier.fillMaxWidth())
            Column { label() }
        }
    }
}
