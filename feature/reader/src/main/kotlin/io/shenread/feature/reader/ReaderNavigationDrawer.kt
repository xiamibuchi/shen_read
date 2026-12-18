package io.shenread.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.Bookmark
import io.shenread.core.ui.component.BookCover

/** Both tabs share one window and one list area; switching does not navigate the reading page. */
@Composable
internal fun ReaderNavigationDrawer(
    book: Book?,
    bookmarks: List<Bookmark>,
    currentBookmark: Bookmark?,
    onAddBookmark: () -> Unit,
    onJumpBookmark: (Bookmark) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onEditNote: (Long, String?, (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    annotations: (@Composable ColumnScope.() -> Unit)? = null,
    directory: @Composable ColumnScope.() -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    ReaderTocDrawer(onDismiss) {
        book?.let { NavigationBookHeader(it) }
        Column(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 0) {
                directory()
            } else if (tab == 2 && annotations != null) {
                annotations()
            } else {
                NavigationBookmarks(
                    bookmarks,
                    currentBookmark,
                    onAddBookmark,
                    onJumpBookmark,
                    onDeleteBookmark,
                    onEditNote,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().selectableGroup().testTag("reader-navigation-tabs")) {
            (
                listOf("目录", "书签") + if (annotations !=
                    null
                ) {
                    listOf("标注")
                } else {
                    emptyList()
                }
                ).forEachIndexed { index, title ->
                Box(
                    Modifier.weight(1f).height(52.dp)
                        .selectable(tab == index, role = Role.Tab, onClick = { tab = index })
                        .testTag("reader-navigation-tab-$index"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (tab ==
                            index
                        ) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun NavigationBookHeader(book: Book) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BookCover(
            book.name,
            book.effectiveCoverUrl,
            Modifier.width(42.dp).height(60.dp),
            sourceUrl = book.origin.takeUnless {
                book.isLocal
            },
            bookId = book.id,
            type = book.type,
            origin = book.origin,
        )
        Text(
            book.name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ColumnScope.NavigationBookmarks(
    bookmarks: List<Bookmark>,
    current: Bookmark?,
    add: () -> Unit,
    jump: (Bookmark) -> Unit,
    remove: (Long) -> Unit,
    editNote: (Long, String?, (Boolean) -> Unit) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<Long?>(null) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.End) {
        TextButton(
            onClick = { if (current == null) add() else remove(current.id) },
            modifier = Modifier.testTag("reader-current-bookmark"),
        ) {
            ShenIcon(if (current == null) ShenIcon.ADD else ShenIcon.CLOSE, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (current == null) "添加当前页书签" else "删除当前页书签")
        }
    }
    if (bookmarks.isEmpty()) {
        Column(
            Modifier.fillMaxWidth().weight(1f).padding(24.dp).testTag("reader-bookmarks-empty"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            ShenIcon(ShenIcon.BOOKMARK, null, Modifier.size(32.dp))
            Spacer(Modifier.height(16.dp))
            Text("暂无书签", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(6.dp))
            Text(
                "点击上方按钮标记当前阅读位置",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("reader-bookmarks-list"), overscrollEffect = null) {
            items(bookmarks, key = { it.id }) { bookmark ->
                NavigationBookmarkRow(bookmark, { jump(bookmark) }, { remove(bookmark.id) }, { editing = bookmark.id })
            }
        }
    }
    bookmarks.firstOrNull { it.id == editing }?.let { bookmark ->
        BookmarkNoteEditor(bookmark, { note, done -> editNote(bookmark.id, note, done) }) { editing = null }
    }
}

@Composable
internal fun NavigationBookmarkRow(bookmark: Bookmark, jump: () -> Unit, remove: () -> Unit, edit: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.Top) {
        Column(
            Modifier.weight(1f).clickable(onClickLabel = "跳到书签", onClick = jump).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                bookmark.chapterTitle.ifBlank { "第 ${bookmark.chapterIndex + 1} 章" },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                bookmark.positionLabel(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            (bookmark.note?.takeIf { it.isNotBlank() } ?: bookmark.excerpt())?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box {
            ShenIconButton(onClick = { menu = true }, Modifier.testTag("reader-bookmark-actions-${bookmark.id}")) {
                ShenIcon(ShenIcon.MORE, "书签操作", Modifier.size(20.dp))
            }
            DropdownMenu(menu, { menu = false }) {
                ShenDropdownMenuItem(text = { Text("编辑备注") }, onClick = {
                    menu = false
                    edit()
                })
                ShenDropdownMenuItem(text = { Text("删除书签") }, onClick = {
                    menu = false
                    remove()
                })
            }
        }
    }
}

/** Shared chapter rows have a comfortable touch height without turning into cards. */
@Composable
internal fun ReaderDirectoryRow(
    title: String,
    selected: Boolean,
    details: String = "",
    titleIndent: Dp = 0.dp,
    action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .selectable(selected, role = Role.Button, onClick = action)
            .padding(start = 20.dp + titleIndent, end = 20.dp, top = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = if (selected) colors.primary else colors.onSurface,
            textDecoration = if (selected) TextDecoration.Underline else null,
        )
        if (details.isNotEmpty()) {
            Text(
                details,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
