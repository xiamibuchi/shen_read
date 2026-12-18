package io.shenread.feature.bookshelf

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import io.shenread.core.model.book.ShelfProgress
import io.shenread.core.ui.component.ShenLazyColumn
import io.shenread.core.ui.component.ShenLazyGrid
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class ShelfCell(val id: String, val offset: IntOffset, val size: IntSize)

@Composable
@Suppress("CyclomaticComplexMethod", "CognitiveComplexMethod", "MagicNumber", "LongMethod")
internal fun ShelfDragBooks(
    books: List<ShelfEntry>,
    listMode: Boolean,
    choosing: Boolean,
    selection: Set<BookId>,
    downloads: Map<BookId, ShelfProgress>,
    onRead: (BookId) -> Unit,
    onSelect: (BookId) -> Unit,
    onMore: (BookSummary, androidx.compose.ui.unit.IntRect) -> Unit,
    onLongPress: (ShelfEntry) -> Unit = {},
    onDrop: (BookId, ShelfEntry) -> Unit = { _, _ -> },
    onFolder: (ShelfEntry) -> Unit = {},
    onSelectFolder: (Long) -> Unit = {},
    selectedFolders: Set<Long> = emptySet(),
    allowGrouping: Boolean = true,
    dragState: ShelfDragState = remember { ShelfDragState() },
    externalDragOverlay: Boolean = false,
    onDragOut: ((BookId) -> Unit)? = null,
    transferGroup: Long? = null,
    acceptTransfers: Boolean = false,
    visibleBookIds: Set<BookId>? = null,
    onCommitDrop: ((ShelfTransferDrop, (Boolean) -> Unit) -> Unit)? = null,
    compact: Boolean = false,
    titleLines: Int = 2,
    showAuthor: Boolean = true,
    showDetails: Boolean = true,
    showMainBadge: Boolean = true,
    updatingBooks: Set<BookId> = emptySet(),
    onReorder: (List<BookId>) -> Unit,
) {
    val ordered = remember { mutableStateListOf<ShelfEntry>() }
    var dragging by remember { mutableStateOf<BookId?>(null) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    var initialOrder by remember { mutableStateOf(emptyList<BookId>()) }
    var mergeTarget by remember { mutableStateOf<ShelfEntry?>(null) }
    var reorderTarget by remember { mutableStateOf<String?>(null) }
    var reorderSince by remember { mutableLongStateOf(0L) }
    var lastReorderPointer by remember { mutableStateOf<Offset?>(null) }
    val measuredCells = remember { mutableMapOf<String, ShelfCell>() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(Rect.Zero) }
    var moved by remember { mutableStateOf(false) }
    var suppressClick by remember { mutableStateOf(false) }
    var payload by remember { mutableStateOf(emptyList<ShelfEntry>()) }
    var pendingDrop by remember { mutableStateOf<ShelfTransferDrop?>(null) }
    var originalPosition by remember { mutableStateOf(Offset.Zero) }
    val merging = mergeTarget != null
    SideEffect {
        if (dragging != null && (transferGroup == null || !dragState.folderExited)) {
            dragState.merging = merging
        }
    }
    val scope = rememberCoroutineScope()
    val latestBooks by rememberUpdatedState(books)
    val latestSelection by rememberUpdatedState(if (choosing) selection else emptySet())
    val latestCommit by rememberUpdatedState(onCommitDrop)
    val density = LocalDensity.current
    val list = rememberLazyListState()
    val grid = rememberLazyGridState()
    LaunchedEffect(books) {
        if (dragging == null) {
            val pending = pendingDrop
            if (pending != null && !shelfDropPublished(books, pending)) return@LaunchedEffect
            pendingDrop = null
            ordered.clear()
            ordered.addAll(books)
        }
    }
    fun cells(): List<ShelfCell> {
        val visible = if (listMode) {
            list.layoutInfo.visibleItemsInfo.map { it.key.toString() }
        } else {
            grid.layoutInfo.visibleItemsInfo.map { it.key.toString() }
        }
        return visible.mapNotNull(measuredCells::get)
    }
    fun move(forceReorder: Boolean) {
        val id = dragging ?: return
        if (acceptTransfers && dragState.folderExited && !viewport.contains(origin + pointer)) {
            mergeTarget = null
            reorderTarget = null
            return
        }
        if (transferGroup != null && dragState.folderExited) return
        if (onDragOut != null && !dragState.panelBounds.contains(origin + pointer)) {
            mergeTarget = null
            reorderTarget = null
            return
        }
        // A layout move must not trigger another move under a stationary finger.
        if (lastReorderPointer?.let { (pointer - it).getDistance() < dragState.touchSlop } == true) return
        val from = ordered.indexOfFirst { it.id == id }
        val visible = cells()
        val target = visible.firstOrNull {
            pointer.x >= it.offset.x && pointer.x < it.offset.x + it.size.width &&
                pointer.y >= it.offset.y && pointer.y < it.offset.y + it.size.height
        } ?: if (acceptTransfers && dragState.folderExited) {
            visible.filterNot { cell -> payload.any { it.id.value == cell.id } }.minByOrNull {
                kotlin.math.abs(pointer.y - it.offset.y - it.size.height / 2) * 4 +
                    kotlin.math.abs(pointer.x - it.offset.x - it.size.width / 2)
            }
        } else {
            null
        }
        if (target == null) {
            mergeTarget = null
            reorderTarget = null
            return
        }
        val to = ordered.indexOfFirst { it.id.value == target.id }
        if (from < 0 || to < 0 || ordered[to].id in payload.map { it.id }.toSet()) {
            mergeTarget = null
            reorderTarget = null
            return
        }
        val centerX = target.offset.x + target.size.width / 2f
        val centerY = target.offset.y + target.size.height / 2f
        val centralFraction = if (mergeTarget?.id?.value == target.id) 0.4f else 0.3f
        val central = kotlin.math.abs(pointer.x - centerX) < target.size.width * centralFraction &&
            kotlin.math.abs(pointer.y - centerY) < target.size.height * centralFraction
        if (allowGrouping && ordered[from].book != null && central) {
            reorderTarget = null
            mergeTarget = ordered[to]
            return
        }
        mergeTarget = null
        if (reorderTarget != target.id) {
            reorderTarget = target.id
            reorderSince = SystemClock.uptimeMillis()
            if (!forceReorder) return
        }
        if (!forceReorder && SystemClock.uptimeMillis() - reorderSince < 250) return
        val ids = payload.map { it.id }.toSet()
        val external = acceptTransfers && dragState.folderExited
        val anchor = if (external && ordered[to].pinned) {
            ordered.firstOrNull { !it.pinned && it.id !in ids } ?: ordered[to]
        } else {
            ordered[to]
        }
        val after = if (!external) {
            null
        } else if (ordered[to].pinned) {
            false
        } else {
            when {
                listMode -> pointer.y >= centerY
                pointer.y < target.offset.y + target.size.height * 0.25f -> false
                pointer.y > target.offset.y + target.size.height * 0.75f -> true
                else -> pointer.x >= centerX
            }
        }
        val next = moveShelfBlock(ordered, ids, anchor.id, after)
        if (next != ordered) {
            ordered.clear()
            ordered.addAll(next)
            lastReorderPointer = pointer
            reorderTarget = null
        }
    }
    val currentMove by rememberUpdatedState(::move)
    val currentDrop by rememberUpdatedState(onDrop)
    val currentReorder by rememberUpdatedState(onReorder)
    val currentLongPress by rememberUpdatedState(onLongPress)
    val currentDragOut by rememberUpdatedState(onDragOut)
    fun restoreTransfer() {
        dragging = null
        mergeTarget = null
        pendingDrop = null
        ordered.clear()
        ordered.addAll(latestBooks)
        dragState.folderExited = false
        dragState.transferGroup = null
        dragState.pending = false
        if (dragState.preview != null) dragState.finish(dragState.startPosition)
    }
    fun commit(drop: ShelfTransferDrop) {
        pendingDrop = drop
        dragState.pending = true
        if (drop.target != null) {
            val ids = drop.books.map { it.id }.toSet()
            val projected = ordered.filterNot { it.id in ids }.map { entry ->
                if (entry.group != null && entry.id == drop.target.id) {
                    entry.copy(members = (entry.members + drop.books.mapNotNull { it.book }).distinctBy { it.id })
                } else {
                    entry
                }
            }
            ordered.clear()
            ordered.addAll(projected)
        }
        latestCommit?.invoke(drop) { success ->
            dragState.pending = false
            if (!success) restoreTransfer()
        }
    }
    fun externalStart(entries: List<ShelfEntry>, group: Long, screen: Offset) {
        payload = entries
        initialOrder = latestBooks.map { it.id }
        ordered.clear()
        ordered.addAll(projectShelfTransfer(latestBooks, entries, group))
        dragging = dragState.preview?.entry?.id?.takeIf { id -> entries.any { it.id == id } } ?: entries.first().id
        moved = true
        pointer = screen - origin
        lastReorderPointer = null
        mergeTarget = null
        reorderTarget = null
    }
    fun externalMove(screen: Offset) {
        pointer = screen - origin
        dragState.transferPointer = screen
        if (!viewport.contains(screen)) {
            mergeTarget = null
            reorderTarget = null
            return
        }
        currentMove(false)
    }
    fun externalEnd(): Boolean {
        if (!viewport.contains(dragState.transferPointer) || mergeTarget?.group?.id == dragState.transferGroup) {
            restoreTransfer()
            return false
        }
        currentMove(true)
        val target = mergeTarget
        if (target?.group?.id == dragState.transferGroup) {
            restoreTransfer()
            return false
        }
        val drop = ShelfTransferDrop(
            payload,
            dragState.transferGroup ?: return false,
            target,
            ordered.map { it.id.value },
            visibleBookIds?.intersect(payload.map { it.id }.toSet()),
        )
        val destination = target?.let { measuredCells[it.id.value] } ?: measuredCells[dragging?.value]
        dragging = null
        mergeTarget = null
        dragState.finish(
            destination?.let { origin + Offset(it.offset.x.toFloat(), it.offset.y.toFloat()) }
                ?: dragState.topLeft,
        )
        commit(drop)
        return true
    }
    val startTransfer by rememberUpdatedState(::externalStart)
    val moveTransfer by rememberUpdatedState(::externalMove)
    val endTransfer by rememberUpdatedState(::externalEnd)
    val cancelTransfer by rememberUpdatedState(::restoreTransfer)
    DisposableEffect(dragState, acceptTransfers) {
        if (acceptTransfers) {
            dragState.transferStart = { entries, group, screen -> startTransfer(entries, group, screen) }
            dragState.transferMove = { moveTransfer(it) }
            dragState.transferEnd = { endTransfer() }
            dragState.transferCancel = { cancelTransfer() }
        }
        onDispose {
            if (acceptTransfers) {
                dragState.transferStart = null
                dragState.transferMove = null
                dragState.transferEnd = null
                dragState.transferCancel = null
            }
        }
    }
    LaunchedEffect(dragging, listMode) {
        while (dragging != null) {
            val height = if (listMode) list.layoutInfo.viewportSize.height else grid.layoutInfo.viewportSize.height
            val edge = with(density) { 64.dp.toPx() }
            val amount = when {
                pointer.y < edge -> -with(density) { 12.dp.toPx() }
                pointer.y > height - edge -> with(density) { 12.dp.toPx() }
                else -> 0f
            }
            val inside = when {
                transferGroup != null && dragState.folderExited -> false
                acceptTransfers && dragState.folderExited -> viewport.contains(origin + pointer)
                else -> onDragOut == null || dragState.panelBounds.contains(origin + pointer)
            }
            if (moved && amount != 0f && inside) {
                val scrolled = if (listMode) list.scrollBy(amount) else grid.scrollBy(amount)
                if (scrolled != 0f) lastReorderPointer = null
            }
            if (moved) currentMove(false)
            delay(16)
        }
    }
    val gesture = Modifier.pointerInput(listMode) {
        var distance = Offset.Zero
        detectShelfDragAfterLongPress(
            onDragStart = { position ->
                if (dragState.pending || dragState.settling) return@detectShelfDragAfterLongPress
                val cell = cells().firstOrNull {
                    Rect(
                        it.offset.x.toFloat(),
                        it.offset.y.toFloat(),
                        (it.offset.x + it.size.width).toFloat(),
                        (it.offset.y + it.size.height).toFloat(),
                    ).contains(position)
                }
                val book = ordered.firstOrNull { it.id.value == cell?.id }
                if (cell != null && book != null) {
                    mergeTarget = null
                    reorderTarget = null
                    dragging = book.id
                    suppressClick = true
                    moved = false
                    distance = Offset.Zero
                    initialOrder = ordered.map { it.id }
                    payload = shelfDragPayload(ordered, book, latestSelection)
                    grab = position - Offset(cell.offset.x.toFloat(), cell.offset.y.toFloat())
                    pointer = position
                    lastReorderPointer = null
                    dragState.touchSlop = viewConfiguration.touchSlop
                    dragState.settling = false
                    dragState.preview = ShelfDragPreview(
                        book,
                        listMode,
                        cell.size,
                        payload,
                        compact,
                        titleLines,
                        showAuthor,
                        showDetails,
                        showMainBadge,
                        book.book?.id in updatingBooks,
                    )
                    dragState.topLeft = origin + pointer - grab
                    originalPosition = dragState.topLeft
                    dragState.startPosition = originalPosition
                }
            },
            onDragEnd = {
                if (dragging != null) {
                    val source = dragging!!
                    if (transferGroup != null && dragState.folderExited) {
                        dragging = null
                        if (dragState.transferEnd?.invoke() != true) dragState.finish(originalPosition)
                        suppressClick = false
                        return@detectShelfDragAfterLongPress
                    }
                    if (moved && currentDragOut == null && !viewport.contains(origin + pointer)) {
                        dragging = null
                        mergeTarget = null
                        ordered.clear()
                        ordered.addAll(latestBooks)
                        dragState.finish(originalPosition)
                        suppressClick = false
                        return@detectShelfDragAfterLongPress
                    }
                    val outside = moved && currentDragOut != null && !dragState.panelBounds.contains(origin + pointer)
                    if (!outside) currentMove(true)
                    val target = mergeTarget
                    val merging = moved && target != null
                    dragging = null
                    if (moved) {
                        val destination = target?.let { measuredCells[it.id.value] } ?: measuredCells[source.value]
                        dragState.finish(
                            destination?.let {
                                origin + Offset(it.offset.x.toFloat(), it.offset.y.toFloat())
                            }
                                ?: originalPosition,
                        )
                    } else {
                        dragState.preview = null
                    }
                    mergeTarget = null
                    val result = ordered.map { it.id }
                    if (outside) {
                        currentDragOut?.invoke(source)
                    } else if (merging) {
                        if (latestCommit != null) {
                            commit(ShelfTransferDrop(payload, transferGroup ?: 0, target, result.map { it.value }))
                        } else {
                            currentDrop(source, target)
                        }
                    } else if (result != initialOrder) {
                        currentReorder(result)
                    }
                    if (!moved) ordered.firstOrNull { it.id == source }?.let(currentLongPress)
                    scope.launch {
                        delay(100)
                        suppressClick = false
                    }
                }
            },
            onDragCancel = {
                if (!moved) ordered.firstOrNull { it.id == dragging }?.let(currentLongPress)
                if (transferGroup != null && dragState.folderExited) dragState.transferCancel?.invoke()
                dragging = null
                dragState.finish(originalPosition)
                mergeTarget = null
                ordered.clear()
                ordered.addAll(latestBooks)
                scope.launch {
                    delay(100)
                    suppressClick = false
                }
            },
        ) { change, amount ->
            if (dragging != null) {
                change.consume()
                distance += amount
                if (distance.getDistance() > viewConfiguration.touchSlop) moved = true
                pointer = change.position
                dragState.topLeft = origin + pointer - grab
                if (moved && transferGroup != null && !dragState.folderExited &&
                    !dragState.folderBounds.inflate(viewConfiguration.touchSlop).contains(origin + pointer) &&
                    dragState.transferStart != null
                ) {
                    dragState.folderExited = true
                    dragState.transferGroup = transferGroup
                    dragState.transferPointer = origin + pointer
                    dragState.transferStart?.invoke(payload, transferGroup, origin + pointer)
                }
                if (transferGroup != null && dragState.folderExited) {
                    dragState.transferMove?.invoke(origin + pointer)
                } else if (moved) {
                    currentMove(false)
                }
            }
        }
    }

    @Composable fun Card(book: ShelfEntry, placement: Modifier, titleHeight: Dp = 0.dp) {
        val active = dragging != null && book.id in payload.map { it.id }.toSet()
        val destination = mergeTarget ?: pendingDrop?.target
        val targeted = destination?.id == book.id
        val placeholderAlpha by animateFloatAsState(
            if (active) {
                if (destination != null) 0f else 0.32f
            } else {
                1f
            },
            label = "shelf-drop-placeholder",
        )
        val targetScale by animateFloatAsState(if (targeted) 1.035f else 1f, label = "shelf-drop-target")
        val modifier = placement.onGloballyPositioned {
            val position = it.positionOnScreen() - origin
            measuredCells[book.id.value] = ShelfCell(
                book.id.value,
                IntOffset(position.x.toInt(), position.y.toInt()),
                it.size,
            )
        }.graphicsLayer {
            alpha = placeholderAlpha
            scaleX = targetScale
            scaleY = targetScale
        }
        if (book.group != null) {
            ShelfFolderCard(
                book,
                listMode,
                choosing,
                if (book.members.isEmpty()) {
                    book.group.id in selectedFolders
                } else {
                    book.members.all { it.id in selection }
                },
                { if (!suppressClick) onFolder(book) },
                { onSelectFolder(book.group.id) },
                modifier,
                hideSelection = dragging != null,
                partiallySelected = book.members.any { it.id in selection } && !book.members.all { it.id in selection },
                titleHeight = titleHeight,
            )
        } else {
            val summary = book.book!!
            ShelfBookCard(
                summary, listMode, choosing, book.id in selection, downloads[book.id],
                { if (!suppressClick) onRead(book.id) }, { onSelect(book.id) }, { onMore(summary, it) },
                modifier = modifier,
                hideSelection = dragging != null,
                mergePreview = targeted,
                compact = compact,
                titleLines = titleLines,
                showAuthor = showAuthor,
                showDetails = showDetails,
                showMainBadge = showMainBadge,
                showPinned = dragging == null && !targeted,
                updating = summary.id in updatingBooks,
                titleHeight = titleHeight,
            )
        }
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().testTag("shelf-books").onGloballyPositioned {
            origin = it.positionOnScreen()
            viewport =
                Rect(origin, androidx.compose.ui.geometry.Size(it.size.width.toFloat(), it.size.height.toFloat()))
            if (acceptTransfers) dragState.shelfBounds = viewport
        }.then(gesture),
    ) {
        if (listMode) {
            ShenLazyColumn(
                Modifier.fillMaxSize(),
                state = list,
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(ordered, key = {
                    it.id.value
                }) { Card(it, Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) }
            }
        } else {
            val baseColumns = if (maxWidth < 360.dp) {
                2
            } else if (maxWidth < 600.dp) {
                3
            } else {
                4
            }
            val columns = baseColumns + if (compact) 1 else 0
            val cells = GridCells.Fixed(columns)
            val padding = 12.dp
            val spacing = 12.dp
            val columnWidths = with(density) {
                with(cells) {
                    calculateCrossAxisCellSizes(
                        availableSize = (constraints.maxWidth - 2 * padding.roundToPx()).coerceAtLeast(0),
                        spacing = spacing.roundToPx(),
                    )
                }
            }
            val measurer = rememberTextMeasurer()
            val bookTitleStyle = shelfBookTitleStyle()
            val folderTitleStyle = MaterialTheme.typography.bodyMedium
            ShenLazyGrid(
                cells,
                Modifier.fillMaxSize(),
                state = grid,
                contentPadding = PaddingValues(padding),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(ordered, key = { _, entry -> entry.id.value }) { index, entry ->
                    val rowStart = index - index % columns
                    // Only measure this row when the grid composes it, using each column's exact pixel width.
                    val rowHeight = if (titleLines > 0) {
                        (rowStart until minOf(rowStart + columns, ordered.size)).maxOf { neighbor ->
                            val item = ordered[neighbor]
                            val group = item.group
                            val width = columnWidths[neighbor - rowStart].coerceAtLeast(0)
                            measurer.measure(
                                text = group?.name ?: item.book!!.name,
                                style = if (group == null) bookTitleStyle else folderTitleStyle,
                                overflow = TextOverflow.Ellipsis,
                                maxLines = if (group == null) titleLines else 1,
                                constraints = Constraints(maxWidth = width),
                            ).size.height
                        }
                    } else {
                        0
                    }
                    Card(
                        entry,
                        Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                        with(density) { rowHeight.toDp() },
                    )
                }
            }
        }
        if (!externalDragOverlay) ShelfDragOverlay(dragState)
    }
}
