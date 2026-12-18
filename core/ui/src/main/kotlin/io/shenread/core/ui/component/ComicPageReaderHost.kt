package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.shenread.core.comic.*
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.comic.ComicPageRule
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.isContinuous

/** Online chapters and local archives share source order, spread grouping and readiness rules. */
@Composable
fun ComicPageReaderHost(
    pages: List<ComicPage>,
    chapterIndex: Int,
    initialProgress: ComicProgress?,
    navigationKey: Any,
    settings: ComicReaderSettings,
    onPosition: (ComicProgress) -> Unit,
    modifier: Modifier = Modifier,
    navigation: ComicPageNavigation? = null,
    onDisplay: (ComicPageDisplay) -> Unit = {},
    pageRules: Map<String, ComicPageRule> = emptyMap(),
    previewPageId: String? = null,
    onClosePreview: () -> Unit = {},
    pageContent: @Composable (Int, ComicPage, ComicLayoutMode, FixedPageCallbacks) -> Unit,
) {
    if (pages.isEmpty()) return
    val position by rememberUpdatedState(onPosition)
    val display by rememberUpdatedState(onDisplay)
    val capture = LocalReadingPositionCapture.current
    val presentation = rememberReadingPresentation(settings) { capture?.capture() }
    val state = remember(navigationKey) {
        ComicHostState((initialProgress ?: ComicProgress(chapterIndex, 0)).bounded(pages.size), navigation?.serial)
    }
    val previewIndex = pages.indexOfFirst { it.id == previewPageId }
    if (previewIndex >= 0) {
        ComicWholePagePreview(pages[previewIndex], previewIndex, modifier, onClosePreview, pageContent)
        return
    }
    val mappings = remember(pages, presentation.smartCrop) { mutableStateMapOf<ComicPanel, ComicViewportMapping>() }
    val ratios = rememberComicRatios(pages)
    val groups by remember(
        pages,
        presentation.layout,
        presentation.direction,
        presentation.pageMode,
        presentation.coverAlone,
        presentation.spreadMode,
        pageRules,
    ) {
        derivedStateOf { comicSpreads(pages, ratios, presentation, pageRules) }
    }
    val continuous = presentation.layout.isContinuous
    val layout = ComicHostLayout(groups, pages.size, ratios, mappings, continuous)
    LaunchedEffect(navigation?.serial) { state.navigate(navigation, groups) }
    // Keep source + original-image coordinates across regrouping, direction and layout changes.
    key(navigationKey, groups, presentation.layout, presentation.direction, presentation.smartCrop) {
        val entry = remember(state.navigationRequest) { state.focused }
        val initialGroup = groups.spreadForSource(state.focused.itemIndex, state.focused.viewport)
        val selected = remember { mutableStateMapOf<Int, ComicPanel>() }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(modifier.then(if (continuous) Modifier.testTag("comic-continuous-viewport") else Modifier)) {
                val hostModifier = Modifier.fillMaxSize().testTag(
                    "comic-settings-${presentation.layout.name}-${presentation.direction.name}-" +
                        "${presentation.pageSpacingDp}-${presentation.preloadAhead}",
                )
                val content: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit = { group, scrolling, callbacks ->
                    ComicSpreadContent(
                        groups[group], pages, entry, scrolling, presentation, callbacks,
                        onReady = { panel -> selected[group] = panel },
                        onRatio = { index, ratio -> ratios[index] = ratio },
                        metadataReady = groups[group].all { ratios[it.sourceIndex] != null },
                        onMapping = layout::mapping,
                        pageContent,
                    )
                }
                val report: (Int, PageViewport) -> Unit = { group, viewport ->
                    commitComicPosition(state, layout, group, selected[group], viewport, position, display)
                }
                if (continuous) {
                    ComicContinuousReaderHost(
                        groups.size,
                        ComicContinuousEntry(
                            navigationKey,
                            state.navigationRequest,
                            initialGroup,
                            layout.toSurface(entry.itemIndex, entry.viewport),
                            layout.mapping(entry.itemIndex, entry.viewport),
                        ),
                        presentation,
                        report,
                        hostModifier,
                        content,
                    )
                } else {
                    FixedPageReaderHost(
                        pageCount = groups.size,
                        initialPage = initialGroup,
                        navigationKey = navigationKey,
                        navigationRequest = state.navigationRequest,
                        effect = if (continuous) ReaderPageTurnEffect.SCROLL else ReaderPageTurnEffect.SLIDE,
                        durationMs = presentation.animationDurationMs,
                        initialViewport = layout.toSurface(entry.itemIndex, entry.viewport),
                        initialViewportKey = layout.mapping(entry.itemIndex, entry.viewport),
                        reverseLayout = presentation.layout == ComicLayoutMode.HORIZONTAL_PAGED &&
                            presentation.direction == ComicReadingDirection.RIGHT_TO_LEFT,
                        vertical = presentation.layout == ComicLayoutMode.VERTICAL_PAGED,
                        pageSpacingDp = presentation.pageSpacingDp,
                        preloadPages = maxOf(presentation.preloadAhead, presentation.preloadBehind),
                        maxPageHeightScreens = null,
                        comicGestures = true,
                        initialScrollOffsetPx = entry.offsetPx.takeIf { entry.viewport == null },
                        onPosition = report,
                        onPageSelected = { state.selected(it, groups) },
                        modifier = hostModifier,
                        pageContent = content,
                    )
                }
            }
        }
    }
}

/** Temporary inspection never emits progress, changes the book policy or navigates the source. */
@Composable
private fun ComicWholePagePreview(
    page: ComicPage,
    index: Int,
    modifier: Modifier,
    close: () -> Unit,
    content: @Composable (Int, ComicPage, ComicLayoutMode, FixedPageCallbacks) -> Unit,
) {
    val events = remember(page.id) { FixedPageCallbacks({}, {}) }
    androidx.activity.compose.BackHandler(onBack = close)
    Box(modifier) {
        content(index, page.copy(part = ComicPagePart.WHOLE), ComicLayoutMode.HORIZONTAL_PAGED, events)
        TextButton(onClick = close, Modifier.align(Alignment.TopEnd).testTag("comic-close-whole-preview")) {
            Text("返回原阅读位置")
        }
    }
}

@Composable
private fun rememberComicRatios(pages: List<ComicPage>): SnapshotStateMap<Int, Float> = remember(pages) {
    mutableStateMapOf<Int, Float>().apply {
        pages.forEachIndexed { index, page ->
            val width = page.widthPx
            val height = page.heightPx
            if (width != null && height != null) put(index, width.toFloat() / height)
        }
    }
}

@Composable
private fun ComicSpreadContent(
    panels: List<ComicPanel>,
    pages: List<ComicPage>,
    entry: ComicProgress,
    scrolling: Boolean,
    settings: ComicReaderSettings,
    callbacks: FixedPageCallbacks,
    onReady: (ComicPanel) -> Unit,
    onRatio: (Int, Float) -> Unit,
    metadataReady: Boolean,
    onMapping: (ComicPanel, ComicViewportMapping) -> Unit,
    content: @Composable (Int, ComicPage, ComicLayoutMode, FixedPageCallbacks) -> Unit,
) {
    val positions = remember(callbacks) { mutableStateMapOf<ComicPanel, PageViewport>() }
    val zooms = remember(callbacks) { mutableStateMapOf<ComicPanel, Float>() }
    val panLocks = remember(callbacks) { mutableStateMapOf<ComicPanel, Boolean>() }
    val pageCallbacks = remember(callbacks) { mutableMapOf<ComicPanel, FixedPageCallbacks>() }
    var focus by remember(callbacks) {
        mutableStateOf(panels.firstOrNull { it.sourceIndex == entry.itemIndex } ?: panels.first())
    }
    val physical = if (settings.direction == ComicReadingDirection.RIGHT_TO_LEFT) panels.reversed() else panels
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(settings.pageSpacingDp.dp)) {
        physical.forEach { panel ->
            key(panel) {
                val events = remember(panel, callbacks) {
                    comicPanelCallbacks(
                        panel,
                        positions,
                        callbacks,
                        zooms,
                        panLocks,
                        onRatio,
                        onMapping,
                        panels.size == 1,
                    ) { focus = panel }
                }
                FixedPageCallbackLifetime(events)
                if (!scrolling) {
                    DisposableEffect(panel, events) {
                        pageCallbacks[panel] = events
                        onDispose { pageCallbacks.remove(panel, events) }
                    }
                }
                events.continuousWindow = callbacks.continuousWindow
                events.initialViewport = if (scrolling) {
                    callbacks.initialViewport
                } else {
                    panel.panelViewport(entry.viewport.takeIf { panel.sourceIndex == entry.itemIndex })
                }
                Box(
                    Modifier.weight(1f).fillMaxHeight().clipToBounds()
                        .testTag("comic-page-${panel.sourceIndex}-${panel.part.name}"),
                ) {
                    content(
                        panel.sourceIndex,
                        pages[panel.sourceIndex].copy(part = panel.part),
                        settings.layout,
                        events,
                    )
                }
            }
        }
    }
    fun report() {
        if (metadataReady && panels.all { it in positions }) {
            onReady(focus)
            callbacks.onPosition(positions.getValue(focus))
        }
    }
    FixedPageViewportRefresh(callbacks.takeUnless { scrolling }) {
        panels.forEach { pageCallbacks[it]?.refreshViewport?.invoke() }
        report()
    }
    LaunchedEffect(metadataReady, focus, positions.toMap()) { report() }
}

private fun comicPanelCallbacks(
    panel: ComicPanel,
    positions: MutableMap<ComicPanel, PageViewport>,
    callbacks: FixedPageCallbacks,
    zooms: MutableMap<ComicPanel, Float>,
    panLocks: MutableMap<ComicPanel, Boolean>,
    onRatio: (Int, Float) -> Unit,
    onMapping: (ComicPanel, ComicViewportMapping) -> Unit,
    single: Boolean,
    focus: () -> Unit,
): FixedPageCallbacks {
    var active = true
    return FixedPageCallbacks(
        onPosition = { viewport ->
            if (active) {
                val previous = positions.put(panel, viewport)
                if (previous != null && previous != viewport) focus()
            }
        },
        onAspectRatio = { ratio ->
            if (active && single && ratio.isFinite() && ratio > 0f) callbacks.onAspectRatio(ratio)
        },
        onSourceAspectRatio = { ratio ->
            if (active && ratio.isFinite() && ratio > 0f) onRatio(panel.sourceIndex, ratio)
        },
        onZoom = { scale ->
            if (active) {
                zooms[panel] = scale
                callbacks.onZoom(zooms.values.maxOrNull() ?: 1f)
            }
        },
        onViewportMapping = { if (active) onMapping(panel, it) },
        onPanLock = { locked ->
            if (active) {
                panLocks[panel] = locked
                callbacks.onPanLock(panLocks.values.any { it })
            }
        },
        onDisposed = {
            active = false
            positions.remove(panel)
            zooms.remove(panel)
            panLocks.remove(panel)
        },
    )
}
