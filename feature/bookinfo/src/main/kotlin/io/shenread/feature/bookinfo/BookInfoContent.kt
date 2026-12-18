package io.shenread.feature.bookinfo

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.OutlinedButton
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.PublicationDetails
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover
import java.text.DateFormat
import java.util.Date

@Composable
internal fun BookInfoContent(
    book: Book,
    onReadClick: () -> Unit,
    onSwitchSource: () -> Unit,
    onDownload: (Int) -> Unit,
    downloadProgress: DownloadProgress?,
    downloadConcurrency: Int,
    onConcurrencyChanged: (Int) -> Unit,
    onShelf: Boolean? = true,
    onToggleShelf: () -> Unit = {},
    publicationDetails: PublicationDetails? = null,
    publicationError: String? = null,
    onRetryPublication: () -> Unit = {},
    bookActions: @Composable () -> Unit = {},
    onSourceEvent: (String, String) -> Unit = { _, _ -> },
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val gutter = if (maxWidth >= 600.dp) 32.dp else 16.dp
        val stacked = maxWidth < 360.dp || LocalDensity.current.fontScale > 1.3f
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = gutter, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            BookSummary(book, stacked, onSourceEvent)
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReadButton(book, onReadClick, Modifier.fillMaxWidth())
                    ShelfButton(onShelf, onToggleShelf, Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ReadButton(book, onReadClick, Modifier.weight(1f))
                    ShelfButton(onShelf, onToggleShelf, Modifier.weight(1f))
                }
            }
            val description = publicationDetails?.fields?.firstOrNull { it.key == "description" }?.value
                ?.takeIf { it.isNotBlank() } ?: book.intro
            if (!description.isNullOrBlank()) {
                InfoSection("简介") {
                    SelectionContainer { Text(description, style = MaterialTheme.typography.bodyLarge) }
                }
            }
            ReadingInfo(book, stacked, onSwitchSource)
            PublicationInfo(book, publicationDetails, publicationError, onRetryPublication, stacked)
            InfoSection("图书管理") {
                if (!book.isLocal && book.type in listOf(BookType.TEXT, BookType.IMAGE)) {
                    DownloadRow(downloadProgress, downloadConcurrency, onConcurrencyChanged, onDownload)
                }
                bookActions()
            }
        }
    }
}

@Composable
private fun BookSummary(book: Book, stacked: Boolean, onSourceEvent: (String, String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        BookCover(
            name = book.name,
            coverUrl = book.effectiveCoverUrl,
            bookId = book.id,
            type = book.type,
            origin = book.origin,
            modifier = Modifier.width(if (stacked) 72.dp else 96.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                book.name,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics {
                    heading()
                }.combinedClickable(
                    interactionSource = null,
                    indication = null,
                    onClick = { onSourceEvent("clickBookName", book.name) },
                    onLongClick = { onSourceEvent("longClickBookName", book.name) },
                ),
            )
            Text(
                book.author.ifBlank { "作者不详" },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.combinedClickable(
                    interactionSource = null,
                    indication = null,
                    onClick = { onSourceEvent("clickAuthor", book.author) },
                    onLongClick = { onSourceEvent("longClickAuthor", book.author) },
                ),
            )
            Text(
                "${book.formatLabel()} · ${if (book.isLocal) "本地书籍" else "书源图书"}",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.combinedClickable(
                    interactionSource = null,
                    indication = null,
                    onClick = { onSourceEvent("clickBookLabel", book.formatLabel()) },
                    onLongClick = { onSourceEvent("longClickBookLabel", book.formatLabel()) },
                ),
            )
        }
    }
}

@Composable
private fun ReadingInfo(book: Book, stacked: Boolean, onSwitchSource: () -> Unit) {
    InfoSection("阅读信息") {
        DetailRow("阅读位置", book.lastReadChapterTitle ?: "尚未开始阅读", stacked)
        if (book.totalChapterCount > 0) {
            DetailRow(
                if (book.type == BookType.IMAGE) "总页数" else "章节数",
                book.totalChapterCount.toString(),
                stacked,
            )
        }
        book.lastReadAt?.takeIf { it > 0 }?.let { DetailRow("上次阅读", formatTime(it), stacked) }
        if (!book.isLocal) {
            DetailRow("当前书源", book.origin, stacked)
            if (book.updatedAt > 0) DetailRow("内容更新", formatTime(book.updatedAt), stacked)
            TextButton(onClick = onSwitchSource) { Text("切换书源") }
        }
    }
}

@Composable
private fun PublicationInfo(
    book: Book,
    publicationDetails: PublicationDetails?,
    publicationError: String?,
    onRetryPublication: () -> Unit,
    stacked: Boolean,
) {
    if (publicationDetails != null) {
        val fields = publicationDetails.fields.filter { it.key != "description" }
        if (fields.isNotEmpty()) {
            InfoSection("出版信息") {
                fields.forEach { DetailRow(publicationFieldLabel(it.key), it.value, stacked) }
            }
        }
        InfoSection("文件信息") {
            DetailRow("文件名称", publicationDetails.fileName, stacked)
            DetailRow("文件格式", book.formatLabel(), stacked)
            DetailRow(
                "原件大小",
                android.text.format.Formatter.formatFileSize(
                    androidx.compose.ui.platform.LocalContext.current,
                    publicationDetails.sizeBytes,
                ),
                stacked,
            )
        }
    }
    publicationError?.let {
        InfoSection("出版信息") {
            Text(it, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onRetryPublication) { Text("重新读取") }
        }
    }
}

@Composable
private fun ReadButton(book: Book, onClick: () -> Unit, modifier: Modifier) {
    Button(onClick, modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.small) {
        Text(book.readActionLabel())
    }
}

@Composable
private fun ShelfButton(onShelf: Boolean?, onClick: () -> Unit, modifier: Modifier) {
    OutlinedButton(
        onClick,
        modifier.heightIn(min = 48.dp),
        enabled = onShelf != null,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(if (onShelf == true) "移出书架" else "加入书架")
    }
}

@Composable
private fun InfoSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 4.dp).semantics { heading() },
        )
        content()
    }
}

@Composable
private fun DetailRow(label: String, value: String, stacked: Boolean) {
    SelectionContainer {
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(value, style = MaterialTheme.typography.bodyLarge)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    label,
                    Modifier.width(88.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

internal fun publicationFieldLabel(key: String): String = when (key) {
    "title" -> "书名"
    "creator" -> "作者"
    "contributor" -> "参与者"
    "publisher" -> "出版社"
    "language" -> "语言"
    "identifier" -> "标识符"
    "subject" -> "分类"
    "rights" -> "版权"
    "date", "date:publication" -> "出版时间"
    "date:creation" -> "创建时间"
    "dcterms:modified", "date:modification", "date:modified" -> "编辑时间"
    "source" -> "来源"
    "type" -> "内容类型"
    "format" -> "格式"
    "relation" -> "关联信息"
    "coverage" -> "覆盖范围"
    "belongs-to-collection", "calibre:series" -> "丛书"
    "group-position", "calibre:series_index" -> "丛书序号"
    else -> key
}

private fun formatTime(value: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    .format(Date(value))

private fun Book.formatLabel(): String = if (isLocal && origin.contains(':')) {
    origin.substringAfter(':').uppercase(java.util.Locale.ROOT)
} else {
    type.label
}
