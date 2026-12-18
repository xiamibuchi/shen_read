@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.feature.reader

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.common.flow.throttleLatest
import io.shenread.core.model.book.ChapterContent
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.ui.component.ReadingViewportCapture
import io.shenread.feature.reader.page.ContinuousTextBlockView
import io.shenread.feature.reader.page.HighlightOverlay
import io.shenread.feature.reader.page.ReaderStyle
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private data class TextListAnchor(val document: ChapterContent, val offset: Int)

/** Stable lazy items retain drag/fling across chapter boundaries; only five source windows are held. */
@OptIn(FlowPreview::class, ExperimentalFoundationApi::class)
@Composable
internal fun ContinuousTextReader(
    state: ReaderUiState.Reading,
    style: ReaderStyle,
    background: Painter,
    overlays: List<HighlightOverlay>,
    viewModel: ReaderViewModel,
    autoTurnIntervalSeconds: Int,
) {
    val initial = requireNotNull(state.document)
    val chrome = LocalReaderChrome.current
    val readerReady = LocalReaderReady.current
    val scope = rememberCoroutineScope()
    val window = remember {
        ContinuousTextWindow(
            initial,
            state.chapterCount,
            scope,
            adjacent = viewModel::adjacentContinuousWindow,
            load = viewModel::loadContinuousWindow,
        )
    }
    val blocks = remember(window.documents) { window.blocks }
    val cacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = .5f) }
    val list = rememberLazyListState()
    val views = remember { mutableMapOf<String, ContinuousTextBlockView>() }
    var readyVersion by remember { mutableIntStateOf(0) }
    var width by remember { mutableIntStateOf(0) }
    var viewportHeight by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var anchor by remember(style.continuousLayoutKey, density, width) {
        mutableStateOf<TextListAnchor?>(
            TextListAnchor(requireNotNull(state.document), viewModel.resumeDisplayOffset(state)),
        )
    }
    var selection by remember { mutableStateOf<Pair<ChapterContent, IntRange>?>(null) }
    var selectedView by remember { mutableStateOf<ContinuousTextBlockView?>(null) }
    var selectedAll by remember { mutableStateOf(false) }
    val searchAnchor by viewModel.searchAnchor.collectAsStateWithLifecycle()
    val hit by viewModel.searchHit.collectAsStateWithLifecycle()
    val searching by viewModel.bookSearchVisible.collectAsStateWithLifecycle()
    val canRequestAdjacent by rememberUpdatedState(anchor == null && selection == null && !searching)
    val edgeScroll = remember(list, window) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (canRequestAdjacent && source == NestedScrollSource.UserInput) {
                    when {
                        available.y < 0 && !list.canScrollForward -> window.extend(false, AdjacentLoadTrigger.Scroll)
                        available.y > 0 && !list.canScrollBackward -> window.extend(true, AdjacentLoadTrigger.Scroll)
                    }
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(searching) { if (searching) list.stopScroll() }
    val speech by viewModel.readAloudState.collectAsStateWithLifecycle()
    val spoken = speech.locator?.takeIf {
        (speech.isPlaying || speech.isPaused) && !speech.isPreview && speech.bookId == state.chapter.bookId.value
    }
    val extra = bookSearchHighlight(state.document, hit.takeIf { searchAnchor != null }, 0x66FFEB3B)

    LaunchedEffect(window) {
        window.extend(true)
        window.extend(false)
    }
    val finishRestore = {
        anchor = null
        readerReady()
    }
    RestoreTextAnchor(anchor, blocks, readyVersion, views, list, viewModel, state.navigationId, finishRestore)
    FollowSpokenText(spoken, window) { anchor = it }
    TextContinuousProgress(
        list,
        blocks,
        views,
        window,
        readyVersion,
        enabled = anchor == null && selection == null && !searching,
        autoTurnActive = LocalReaderPageTurn.current?.autoTurn == true,
        onPosition = { document, offset ->
            viewModel.recordContinuousPosition(document, offset, state.navigationId)
        },
    )
    ContinuousPageTurns(
        list = list,
        window = window,
        selecting = selection != null,
        restoring = anchor != null,
        viewportHeight = viewportHeight,
        intervalSeconds = autoTurnIntervalSeconds,
        scope = scope,
    )
    Box(Modifier.fillMaxSize().drawBehind { with(background) { draw(size) } }) {
        LazyColumn(
            state = list,
            cacheWindow = cacheWindow,
            contentPadding = PaddingValues(
                bottom = with(density) {
                    (viewportHeight - (views[blocks.last().key]?.height ?: viewportHeight)).coerceAtLeast(0).toDp()
                },
            ),
            userScrollEnabled = anchor == null && selection == null,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(LocalReaderInsets.current)
                .nestedScroll(edgeScroll)
                .padding(horizontal = style.horizontalMarginDp.dp)
                .padding(
                    top = READING_HEADER_HEIGHT + style.verticalMarginDp.dp,
                    bottom =
                        READING_FOOTER_HEIGHT + style.verticalMarginDp.dp,
                )
                .onSizeChanged {
                    width = it.width
                    viewportHeight = it.height
                }
                .testTag(if (anchor == null) "text-continuous-ready" else "text-continuous-loading"),
        ) {
            items(blocks, key = { it.key }) { block ->
                ContinuousTextRow(
                    block,
                    style,
                    views,
                    blockHighlights(block, state.document, overlays + extra + spokenHighlight(state.document, spoken)) +
                        if (selectedAll && selection?.first === block.document) {
                            listOf(HighlightOverlay(block.text.indices, 0x5036594C))
                        } else {
                            emptyList()
                        },
                    onReady = { readyVersion++ },
                    onClearSelection = { view ->
                        clearIfSelected(view, selectedView) {
                            selection = null
                            selectedAll = false
                        }
                    },
                    onTap = {
                        handleContinuousTap(selection != null, {
                            selectedView?.clearSelection()
                            selection = null
                            selectedAll = false
                        }, {
                            chrome.visible = !chrome.visible
                        })
                    },
                    onSelection = { view, range ->
                        selectedAll = false
                        val actual = (range.first + block.start)..(range.last + block.start)
                        viewModel.recordContinuousPosition(block.document, actual.first, state.navigationId)
                        selectedView = view
                        selection = block.document to actual
                    },
                )
            }
        }
        if (anchor == null && !list.canScrollForward) {
            AdjacentTextStatus(
                window.loadState(previous = false),
                onRetry = { window.extend(false, AdjacentLoadTrigger.Retry) },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 108.dp),
            )
        }
        if (anchor == null && !list.canScrollBackward) {
            AdjacentTextStatus(
                window.loadState(previous = true),
                onRetry = { window.extend(true, AdjacentLoadTrigger.Retry) },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = READING_HEADER_HEIGHT),
                label = "上一章",
            )
        }
    }
    ContinuousSelectionActions(
        selection,
        state,
        viewModel,
        selectedView,
        onSelectAll = { document ->
            selectedAll = true
            selection = document to document.text.indices
        },
        onDismiss = {
            selection = null
            selectedAll = false
        },
    )
}

@Composable
private fun AdjacentTextStatus(state: AdjacentLoad, onRetry: () -> Unit, modifier: Modifier, label: String = "下一章") {
    when (state) {
        AdjacentLoad.Idle -> Unit
        AdjacentLoad.Loading -> ReaderLoadNotice("正在加载$label…", modifier)
        is AdjacentLoad.Failed -> ReaderLoadNotice("$label · ${state.message}", modifier, retry = onRetry)
    }
}

private const val AUTO_SCROLL_FRACTION = 0.85f
private const val AUTO_SCROLL_ANIMATION_MS = 450
private const val NANOS_PER_SECOND = 1_000_000_000f
private const val MAX_FRAME_SECONDS = 0.1f

/** Auto turn and volume keys scroll one viewport in continuous mode and extend the window at edges. */
@Composable
internal fun ContinuousPageTurns(
    list: androidx.compose.foundation.lazy.LazyListState,
    window: ContinuousTextWindow,
    selecting: Boolean,
    restoring: Boolean,
    viewportHeight: Int,
    intervalSeconds: Int,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val controls = LocalReaderPageTurn.current
    DisposableEffect(controls) {
        controls?.useSmoothAutoScroll(true)
        onDispose { controls?.useSmoothAutoScroll(false) }
    }
    ContinuousPageTurnSource(list, window, selecting, restoring, viewportHeight, scope)
    ContinuousSmoothScroll(
        list,
        window,
        selecting,
        restoring,
        viewportHeight,
        intervalSeconds,
        scope,
    )
}

@Composable
private fun ContinuousPageTurnSource(
    list: androidx.compose.foundation.lazy.LazyListState,
    window: ContinuousTextWindow,
    selecting: Boolean,
    restoring: Boolean,
    viewportHeight: Int,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val moreBelow = { window.target(false) != null }
    val moreAbove = { window.target(true) != null }
    fun scrollByViewport(forward: Boolean): Boolean {
        val height = list.layoutInfo.viewportSize.height.toFloat().takeIf { it > 0f } ?: viewportHeight.toFloat()
        if (height <= 0f) return true
        scope.launch {
            list.animateScrollBy(
                (if (forward) 1 else -1) * height * AUTO_SCROLL_FRACTION,
                tween(AUTO_SCROLL_ANIMATION_MS),
            )
        }
        return true
    }
    ReaderPageTurnSource(
        next = {
            when {
                selecting || restoring -> true

                list.isScrollInProgress -> true

                list.canScrollForward -> scrollByViewport(forward = true)

                moreBelow() -> {
                    window.extend(false, AdjacentLoadTrigger.Scroll)
                    true
                }

                else -> false
            }
        },
        previous = {
            when {
                selecting || restoring -> true

                list.isScrollInProgress -> true

                list.canScrollBackward -> scrollByViewport(forward = false)

                moreAbove() -> {
                    window.extend(true, AdjacentLoadTrigger.Scroll)
                    true
                }

                else -> false
            }
        },
        canNext = { list.canScrollForward || moreBelow() },
        paused = { selecting || restoring },
    )
}

/** Frame-paced constant scrolling; the interval is one screen's travel time. */
@Composable
private fun ContinuousSmoothScroll(
    list: androidx.compose.foundation.lazy.LazyListState,
    window: ContinuousTextWindow,
    selecting: Boolean,
    restoring: Boolean,
    viewportHeight: Int,
    intervalSeconds: Int,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val controls = LocalReaderPageTurn.current
    val active = controls.smoothAutoScrollActive(selecting, restoring)
    val moreBelow = { window.target(false) != null }
    LaunchedEffect(active, intervalSeconds) {
        val turnControls = controls ?: return@LaunchedEffect
        if (!active || intervalSeconds <= 0) return@LaunchedEffect
        var last = 0L
        while (isActive) {
            withFrameNanos { frame ->
                applySmoothDelta(list, intervalSeconds, viewportHeight, frame, last)
                last = frame
            }
            if (!list.canScrollForward) {
                if (moreBelow()) {
                    window.extend(false)
                } else {
                    turnControls.stopAutoTurn()
                    turnControls.notifier?.let { notify -> scope.launch { notify("已到最后一页，自动翻页已停止") } }
                    return@LaunchedEffect
                }
            }
        }
    }
}

private fun ReaderPageTurnControls?.smoothAutoScrollActive(selecting: Boolean, restoring: Boolean): Boolean {
    if (this == null || !autoTurn) return false
    if (pausedByUser || externallyPaused) return false
    return !selecting && !restoring
}

private fun applySmoothDelta(
    list: androidx.compose.foundation.lazy.LazyListState,
    intervalSeconds: Int,
    viewportHeight: Int,
    frame: Long,
    last: Long,
) {
    if (last == 0L) return
    val seconds = ((frame - last) / NANOS_PER_SECOND).coerceAtMost(MAX_FRAME_SECONDS)
    val height = list.layoutInfo.viewportSize.height.toFloat().takeIf { it > 0f } ?: viewportHeight.toFloat()
    if (height > 0f && !list.isScrollInProgress) {
        list.dispatchRawDelta(height * AUTO_SCROLL_FRACTION / intervalSeconds * seconds)
    }
}

private fun clearIfSelected(view: ContinuousTextBlockView, selectedView: ContinuousTextBlockView?, clear: () -> Unit) {
    if (view === selectedView) clear()
}

private fun handleContinuousTap(hasSelection: Boolean, clear: () -> Unit, toggleChrome: () -> Unit) {
    if (hasSelection) clear() else toggleChrome()
}

@Composable
private fun ContinuousSelectionActions(
    selection: Pair<ChapterContent, IntRange>?,
    state: ReaderUiState.Reading,
    viewModel: ReaderViewModel,
    selectedView: ContinuousTextBlockView?,
    onSelectAll: (ChapterContent) -> Unit,
    onDismiss: () -> Unit,
) {
    var translationText by remember(state.navigationId) { mutableStateOf<String?>(null) }
    translationText?.let { ReaderSelectionTranslation(it) { translationText = null } }
    val selected = selection ?: return
    val document = selected.first
    ReaderSelectionActions(
        selected.second,
        state.copy(chapter = document.chapter, content = document.text, document = document),
        viewModel,
        { selectedView?.clearSelection() },
        selectAll = {
            selectedView?.clearSelection()
            onSelectAll(document)
        },
        anchor = selectedView?.selectionBoundsInWindow(),
        onTranslate = { translationText = it },
        onClear = onDismiss,
    )
}

@Composable
private fun RestoreTextAnchor(
    anchor: TextListAnchor?,
    blocks: List<ContinuousTextBlock>,
    readyVersion: Int,
    views: Map<String, ContinuousTextBlockView>,
    list: androidx.compose.foundation.lazy.LazyListState,
    viewModel: ReaderViewModel,
    navigationId: Long,
    onRestored: () -> Unit,
) {
    val restored by rememberUpdatedState(onRestored)
    LaunchedEffect(anchor) {
        if (anchor != null) {
            delay(TEXT_ANCHOR_TIMEOUT_MS)
            restored()
        }
    }
    LaunchedEffect(anchor, blocks, readyVersion) {
        val target = anchor ?: return@LaunchedEffect
        val index = anchorBlockIndex(blocks, target)
        if (index < 0) {
            restored()
            return@LaunchedEffect
        }
        val block = blocks[index]
        val view = views[block.key]
        if (view?.ready != true) {
            list.scrollToItem(index)
        } else {
            list.scrollToItem(index, view.topAtOffset(target.offset - block.start))
            withFrameNanos { }
            viewModel.recordContinuousPosition(target.document, target.offset, navigationId)
            restored()
        }
    }
}

private const val TEXT_ANCHOR_TIMEOUT_MS = 5_000L

@Composable
private fun FollowSpokenText(
    spoken: ReadingLocator?,
    window: ContinuousTextWindow,
    onAnchor: (TextListAnchor) -> Unit,
) {
    LaunchedEffect(spoken) {
        val value = spoken ?: return@LaunchedEffect
        val document = window.documents.firstOrNull {
            val start = it.canonicalStart + it.windowOffset
            it.chapter.index == value.chapterIndex && it.revision == value.revision &&
                value.offset in start..start + it.originalText.length
        } ?: return@LaunchedEffect
        val original = (value.offset - document.canonicalStart - document.windowOffset).toInt()
        onAnchor(TextListAnchor(document, document.offsetMap.toDisplay(original)))
    }
}

private fun anchorBlockIndex(blocks: List<ContinuousTextBlock>, target: TextListAnchor): Int = blocks.indexOfFirst {
    textWindowKey(it.document) == textWindowKey(target.document) &&
        target.offset in it.start..it.end && (target.offset < it.end || it.end == it.document.text.length)
}

@Composable
private fun ContinuousTextRow(
    block: ContinuousTextBlock,
    style: ReaderStyle,
    views: MutableMap<String, ContinuousTextBlockView>,
    highlights: List<HighlightOverlay>,
    onReady: () -> Unit,
    onSelection: (ContinuousTextBlockView, IntRange) -> Unit,
    onClearSelection: (ContinuousTextBlockView) -> Unit,
    onTap: () -> Unit,
) {
    AndroidView(
        factory = { context -> ContinuousTextBlockView(context) },
        update = { view ->
            views[block.key] = view
            view.onReady = onReady
            view.onSelection = { onSelection(view, it) }
            view.onSelectionCleared = { onClearSelection(view) }
            view.setOnClickListener { onTap() }
            view.bind(block.text, style)
            view.highlights = highlights
        },
        onRelease = { view ->
            views.remove(block.key)
            view.release()
        },
        modifier = Modifier.fillMaxWidth().testTag(
            "text-scroll-block:" + block.document.chapter.index + ":" + block.start,
        ),
    )
}

private fun blockHighlights(
    block: ContinuousTextBlock,
    active: ChapterContent?,
    highlights: List<HighlightOverlay>,
): List<HighlightOverlay> {
    if (active == null || textWindowKey(block.document) != textWindowKey(active)) return emptyList()
    return highlights.mapNotNull { item ->
        val start = maxOf(item.range.first, block.start)
        val end = minOf(item.range.last + 1, block.end)
        if (end > start) item.copy(range = (start - block.start) until (end - block.start)) else null
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun TextContinuousProgress(
    list: androidx.compose.foundation.lazy.LazyListState,
    blocks: List<ContinuousTextBlock>,
    views: Map<String, ContinuousTextBlockView>,
    window: ContinuousTextWindow,
    readyVersion: Int,
    enabled: Boolean,
    autoTurnActive: Boolean,
    onPosition: (ChapterContent, Int) -> Unit,
) {
    var moved by remember(enabled) { mutableStateOf(false) }
    val publish by rememberUpdatedState(onPosition)
    val initialViewport = remember(list, enabled) { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
    fun report(index: Int, top: Int) {
        val block = blocks.getOrNull(index) ?: return
        views[block.key]?.takeIf { it.ready }?.let { view ->
            publish(block.document, block.start + view.offsetAtTop(top))
        }
    }
    ReadingViewportCapture {
        val (index, top) = visibleTextViewport(list, blocks) ?: return@ReadingViewportCapture
        if (enabled && (moved || initialViewport != (index to top))) report(index, top)
    }
    LaunchedEffect(list, enabled, autoTurnActive) {
        snapshotFlow { list.isScrollInProgress || autoTurnActive }.collect { if (it && enabled) moved = true }
    }
    LaunchedEffect(list, blocks, enabled, readyVersion) {
        snapshotFlow { visibleTextViewport(list, blocks) }.throttleLatest(80).collect { sample ->
            val (index, top, last) = sample ?: return@collect
            if (enabled && sample == visibleTextViewport(list, blocks)) {
                // Track the document that is actually under the viewport even while its
                // paragraph layout is still being prepared. Window eviction uses this focus
                // to retain the current chapter and the forward edge while scrolling quickly.
                window.focus(blocks[index].document)
                if (moved) report(index, top)
            }
            if (index <= 2) window.extend(true)
            if (last >= blocks.lastIndex - 2) window.extend(false)
        }
    }
}

private fun visibleTextViewport(
    list: androidx.compose.foundation.lazy.LazyListState,
    blocks: List<ContinuousTextBlock>,
): Triple<Int, Int, Int>? {
    val visible = list.layoutInfo.visibleItemsInfo
    val first = visible.firstOrNull { it.index == list.firstVisibleItemIndex } ?: return null
    val last = visible.lastOrNull() ?: return null
    // The layout can still have the previous item indices after prepending or evicting windows.
    if (blocks.getOrNull(first.index)?.key != first.key || blocks.getOrNull(last.index)?.key != last.key) return null
    return Triple(first.index, list.firstVisibleItemScrollOffset, last.index)
}
