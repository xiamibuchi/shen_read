package io.shenread.feature.bookshelf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.ShenLazyColumn
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val MILLIS_PER_MINUTE = 60_000L

@Composable
internal fun ShelfHistory(
    books: List<BookSummary>,
    choosing: Boolean,
    selection: Set<BookId>,
    downloads: Map<BookId, ShelfProgress>,
    sessionStats: Map<BookId, ReadingSessionStats>,
    onSessionDetails: (BookId) -> Unit,
    onRead: (BookId) -> Unit,
    onSelect: (BookId) -> Unit,
    onMore: (BookSummary, IntRect) -> Unit,
    onLongPress: (BookId) -> Unit,
    compact: Boolean = false,
    titleLines: Int = 2,
    showAuthor: Boolean = true,
    showDetails: Boolean = true,
    showMainBadge: Boolean = true,
    updatingBooks: Set<BookId> = emptySet(),
) {
    val zone = ZoneId.systemDefault()
    ShenLazyColumn(
        Modifier.fillMaxSize().testTag("shelf-history-list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(books, key = { it.id.value }) { book ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        book.lastReadAt?.let { time ->
                            Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
                                .format(DateTimeFormatter.ofPattern("yyyy年M月d日"))
                        } ?: "更早阅读",
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    sessionStats[book.id]?.takeIf { it.sessionCount > 0 }?.let { stats ->
                        Text(
                            "阅读 ${stats.sessionCount} 次 · ${formatSessionDuration(stats.totalDurationMs)}",
                            Modifier.clickable(
                                interactionSource = MutableInteractionSource(),
                                indication = null,
                                onClick = { onSessionDetails(book.id) },
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
                ShelfBookCard(
                    book,
                    true,
                    choosing,
                    book.id in selection,
                    downloads[book.id],
                    { onRead(book.id) },
                    { onSelect(book.id) },
                    { onMore(book, it) },
                    onLongPress = { onLongPress(book.id) },
                    compact = compact,
                    titleLines = titleLines,
                    showAuthor = showAuthor,
                    showDetails = showDetails,
                    showMainBadge = showMainBadge,
                    showPinned = false,
                    updating = book.id in updatingBooks,
                )
            }
        }
    }
}

private fun formatSessionDuration(durationMs: Long): String {
    val minutes = durationMs / MILLIS_PER_MINUTE
    return if (minutes <= 0) "不足 1 分钟" else "$minutes 分钟"
}
