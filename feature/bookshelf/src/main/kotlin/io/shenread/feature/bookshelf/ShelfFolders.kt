package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntRect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.ShelfDensity
import io.shenread.core.model.book.ShelfProgress

@Composable
internal fun ShelfFolders(
    model: BookshelfViewModel,
    books: List<BookSummary>,
    listMode: Boolean,
    choosing: Boolean,
    selection: Set<BookId>,
    downloads: Map<BookId, ShelfProgress>,
    onRead: (BookId) -> Unit,
    onMore: (BookSummary, IntRect) -> Unit,
    density: ShelfDensity = ShelfDensity.NORMAL,
    titleLines: Int = 2,
    showAuthor: Boolean = true,
    showDetails: Boolean = true,
    showMainBadge: Boolean = true,
    updatingBooks: Set<BookId> = emptySet(),
) {
    val dragState = LocalShelfDragState.current ?: remember { ShelfDragState() }
    val groups by model.groups.collectAsStateWithLifecycle()
    val pins by model.folderPins.collectAsStateWithLifecycle()
    val order by model.folderOrder.collectAsStateWithLifecycle()
    val time by model.folderOrderTime.collectAsStateWithLifecycle()
    val selectedFolders by model.selectedFolders.collectAsStateWithLifecycle()
    val opened by model.selectedGroup.collectAsStateWithLifecycle()
    val raw by model.unfilteredShelf.collectAsStateWithLifecycle()
    val query by model.query.collectAsStateWithLifecycle()
    val filter by model.filter.collectAsStateWithLifecycle()
    val type by model.bookType.collectAsStateWithLifecycle()
    val allBooks = filterBooks(
        (raw as? BookshelfUiState.Success)?.books ?: books,
        "",
        if (filter == BookshelfFilter.ARCHIVED) BookshelfFilter.ARCHIVED else BookshelfFilter.ALL,
    )
    val filtering = query.isNotBlank() || filter != BookshelfFilter.ALL || type != ShelfTypeFilter.ALL
    val visible = books.map { it.id }.toSet()
    val entries = shelfEntries(allBooks, groups, pins).filter { entry ->
        if (entry.group == null) entry.id in visible else !filtering || entry.members.any { it.id in visible }
    }
    ShelfDragBooks(
        orderShelfEntries(entries, order, time), listMode, choosing, selection, downloads,
        onRead = { if (choosing) model.toggleSelection(it) else onRead(it) },
        onSelect = model::toggleSelection, onMore = onMore,
        onLongPress = model::selectEntry,
        onReorder = { model.reorderEntries(0, it.map { id -> id.value }) },
        onDrop = model::dropBook, onFolder = { model.selectGroup(it.group!!.id) },
        onSelectFolder = model::toggleFolder, selectedFolders = selectedFolders,
        dragState = dragState, externalDragOverlay = opened > 0, acceptTransfers = true,
        onCommitDrop = model::commitShelfDrop,
        visibleBookIds = books.map { it.id }.toSet(),
        compact = density == ShelfDensity.COMPACT,
        titleLines = titleLines,
        showAuthor = showAuthor,
        showDetails = showDetails,
        showMainBadge = showMainBadge,
        updatingBooks = updatingBooks,
    )
    groups.firstOrNull { it.id == opened }?.let { group ->
        ShelfFolderDialog(
            model,
            group,
            allBooks,
            listMode,
            choosing,
            selection,
            downloads,
            onRead,
            onMore,
            dragState,
            density,
            titleLines,
            showAuthor,
            showDetails,
            showMainBadge,
            updatingBooks,
        )
    }
}

@Composable
private fun ShelfFolderDialog(
    model: BookshelfViewModel,
    group: io.shenread.core.model.book.BookGroup,
    books: List<BookSummary>,
    listMode: Boolean,
    choosing: Boolean,
    selection: Set<BookId>,
    downloads: Map<BookId, ShelfProgress>,
    onRead: (BookId) -> Unit,
    onMore: (BookSummary, IntRect) -> Unit,
    dragState: ShelfDragState,
    density: ShelfDensity,
    titleLines: Int,
    showAuthor: Boolean,
    showDetails: Boolean,
    showMainBadge: Boolean,
    updatingBooks: Set<BookId>,
) {
    val dialogs = LocalShelfDialogs.current
    val selectedCount = books.count { it.groupId == group.id && it.id in selection }
    val bottomBar: (@Composable () -> Unit)? = if (choosing && dialogs != null) {
        { ShelfBatchBar(model, dialogs) }
    } else {
        null
    }
    ShelfFolderWindow(
        group,
        { model.selectGroup(0) },
        { model.renameGroup(group.id, it) },
        { model.setGroupPrivate(group.id, !group.isPrivate) },
        dragState,
        bottomBar,
    ) {
        Column {
            ShelfFolderSelection(model, choosing, selectedCount, books.count { it.groupId == group.id })
            Box(Modifier.weight(1f)) {
                ShelfDragBooks(
                    books.filter { it.groupId == group.id }.map { ShelfEntry(book = it) },
                    listMode, choosing, selection, downloads,
                    onRead = { if (choosing) model.toggleSelection(it) else onRead(it) },
                    onSelect = model::toggleSelection, onMore = onMore,
                    onLongPress = model::selectEntry, allowGrouping = false,
                    dragState = dragState, externalDragOverlay = true,
                    transferGroup = group.id,
                    onReorder = { model.reorderEntries(group.id, it.map { id -> id.value }) },
                    compact = density == ShelfDensity.COMPACT,
                    titleLines = titleLines,
                    showAuthor = showAuthor,
                    showDetails = showDetails,
                    showMainBadge = showMainBadge,
                    updatingBooks = updatingBooks,
                )
            }
        }
    }
}

@Composable
private fun ShelfFolderSelection(model: BookshelfViewModel, choosing: Boolean, selected: Int, total: Int) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        TextButton(onClick = {
            if (choosing) model.cancelFolderSelection() else model.setSelectionMode(true)
        }) { Text(if (choosing) "取消" else "多选") }
        Text(
            if (choosing) "已选 $selected 本" else "$total 本",
            Modifier.weight(1f),
            style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
        )
        if (choosing) {
            ShelfSelectionButtons(
                model::invertVisible,
                model::selectRange,
                model::selectVisible,
            )
        }
    }
}

@Composable
internal fun ShelfEmptyFolders(
    model: BookshelfViewModel,
    query: String,
    filter: BookshelfFilter,
    group: Long,
    onFind: () -> Unit,
    onImport: () -> Unit,
    onRead: (BookId) -> Unit,
    onMore: (BookSummary, IntRect) -> Unit,
) {
    val groups by model.groups.collectAsStateWithLifecycle()
    val list by model.listMode.collectAsStateWithLifecycle()
    val choosing by model.selectionMode.collectAsStateWithLifecycle()
    val selection by model.selection.collectAsStateWithLifecycle()
    val type by model.bookType.collectAsStateWithLifecycle()
    if (groups.isNotEmpty() && query.isBlank() && filter == BookshelfFilter.ALL && type == ShelfTypeFilter.ALL) {
        ShelfFolders(model, emptyList(), list, choosing, selection, emptyMap(), onRead, onMore)
    } else {
        ShelfEmpty(query, filter, group, onFind, onImport)
    }
}
