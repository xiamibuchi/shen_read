@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.core.ui.component

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerScope
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ReaderColumnMode
import io.shenread.core.model.settings.ReaderPageTurnEffect
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** Lazy page hosting. Only settled, successfully displayed pages can become the reading position. */
@Composable
fun FixedPageReaderHost(
    pageCount: Int,
    initialPage: Int,
    navigationKey: Any,
    effect: ReaderPageTurnEffect,
    durationMs: Int,
    initialViewport: PageViewport?,
    onPosition: (Int, PageViewport) -> Unit,
    modifier: Modifier = Modifier,
    navigationRequest: Long = 0,
    columnMode: ReaderColumnMode = ReaderColumnMode.SINGLE,
    onColumnsChanged: (Int) -> Unit = {},
    turnLimiter: ReaderTurnLimiter? = null,
    vertical: Boolean = false,
    pageSpacingDp: Int = 0,
    reverseLayout: Boolean = false,
    preloadPages: Int = 0,
    maxPageHeightScreens: Int? = 8,
    initialScrollOffsetPx: Int? = null,
    onPageSelected: (Int) -> Unit = {},
    initialViewportKey: Any? = null,
    comicGestures: Boolean = false,
    pageContent: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit,
) {
    if (pageCount <= 0) return
    val limiter = turnLimiter ?: remember(navigationKey) { ReaderTurnLimiter() }
    if (columnMode != ReaderColumnMode.SINGLE) {
        AdaptiveFixedPages(
            pageCount, initialPage, navigationKey, effect, durationMs, initialViewport, onPosition,
            modifier, navigationRequest, columnMode, onColumnsChanged, limiter, pageContent,
        )
        return
    }
    LaunchedEffect(Unit) { onColumnsChanged(1) }
    val positionCallback by rememberUpdatedState(onPosition)
    val positions =
        remember(navigationKey, effect == ReaderPageTurnEffect.SCROLL) { mutableStateMapOf<Int, PageViewport>() }
    val ratios = remember { mutableStateMapOf<Int, Float>() }
    val zooms = remember(navigationKey) { mutableStateMapOf<Int, Float>() }
    val panLocks = remember(navigationKey) { mutableStateMapOf<Int, Boolean>() }
    if (effect == ReaderPageTurnEffect.SCROLL) {
        ContinuousPages(
            pageCount,
            initialPage,
            navigationKey,
            navigationRequest,
            initialViewport,
            ratios,
            positions,
            positionCallback,
            modifier,
            pageSpacingDp,
            maxPageHeightScreens,
            initialScrollOffsetPx,
            initialViewportKey,
            { index -> fixedPageCallbacks(index, positions, ratios) },
            pageContent,
        )
    } else {
        val pager = rememberPagerState(initialPage.coerceIn(0, pageCount - 1)) { pageCount }
        val effectiveDuration = durationMs.coerceIn(
            0,
            io.shenread.core.model.settings.ReaderSettings.MAX_PAGE_TURN_DURATION_MS,
        )
        val scope = rememberCoroutineScope()
        val pageCallbacks = remember(pager, navigationKey) { mutableMapOf<Int, FixedPageCallbacks>() }
            .takeIf { comicGestures }
        val active = fixedPageLifecycle {
            val settled = pager.settledPage
            scope.launch {
                pager.stopScroll(MutatePriority.PreventUserInput)
                pager.scrollToPage(settled)
            }
        }
        FixedPageNavigation(pager, initialPage, navigationKey, navigationRequest, effect, effectiveDuration)
        val pageSelected by rememberUpdatedState(onPageSelected)
        TrackPagerPosition(pager, active, positions, pageCallbacks, positionCallback)
        LaunchedEffect(pager, navigationKey) {
            snapshotFlow { pager.currentPage }.distinctUntilChanged().collect { pageSelected(it) }
        }
        val zoom = zooms[pager.settledPage] ?: positions[pager.settledPage]?.zoom ?: 1f
        val canTurn = zoom <= 1.01f && panLocks[pager.settledPage] != true
        val pagerModifier = modifier.clipToBounds().readerPageTurnGuard(pager, limiter, canTurn, reverseLayout)
        val fling = readerFlingBehavior(
            PagerDefaults.flingBehavior(
                state = pager,
                snapAnimationSpec = tween(if (effect == ReaderPageTurnEffect.NONE) 0 else effectiveDuration),
            ),
        )
        val drawPage: @Composable PagerScope.(Int) -> Unit = { index ->
            val offset = pager.currentPage - index + pager.currentPageOffsetFraction
            val selected = if (effectiveDuration == 0) ReaderPageTurnEffect.NONE else effect
            Box(Modifier.fillMaxSize().pagePresentation(selected, offset)) {
                val callbacks = remember(index, navigationKey) {
                    fixedPageCallbacks(
                        index,
                        positions,
                        ratios,
                        zooms.takeIf { comicGestures },
                        panLocks.takeIf { comicGestures },
                    )
                }
                FixedPageCallbackLifetime(callbacks)
                RegisterPagerViewport(pageCallbacks, index, callbacks)
                pageContent(index, false, callbacks)
            }
        }
        if (vertical) {
            VerticalPager(
                state = pager,
                modifier = pagerModifier,
                beyondViewportPageCount = preloadPages.coerceIn(0, 3),
                pageSpacing = pageSpacingDp.dp,
                userScrollEnabled = canTurn,
                flingBehavior = fling,
                pageContent = drawPage,
            )
        } else {
            HorizontalPager(
                state = pager,
                reverseLayout = reverseLayout,
                modifier = pagerModifier,
                beyondViewportPageCount = preloadPages.coerceIn(0, 3),
                pageSpacing = pageSpacingDp.dp,
                userScrollEnabled = canTurn,
                flingBehavior = fling,
                pageContent = drawPage,
            )
        }
    }
}

@Composable
private fun RegisterPagerViewport(
    pages: MutableMap<Int, FixedPageCallbacks>?,
    index: Int,
    callbacks: FixedPageCallbacks,
) {
    if (pages == null) return
    DisposableEffect(index, callbacks) {
        pages[index] = callbacks
        onDispose { pages.remove(index, callbacks) }
    }
}

@Composable
private fun TrackPagerPosition(
    pager: PagerState,
    active: State<Boolean>,
    positions: Map<Int, PageViewport>,
    pages: Map<Int, FixedPageCallbacks>?,
    onPosition: (Int, PageViewport) -> Unit,
) {
    val report by rememberUpdatedState(onPosition)
    fun settled() = positions[pager.settledPage]?.let { pager.settledPage to it }
    if (pages != null) {
        ReadingViewportCapture {
            if (!pager.isScrollInProgress) {
                pages[pager.settledPage]?.refreshViewport?.invoke()
                settled()?.let { (page, position) -> report(page, position) }
            }
        }
    }
    LaunchedEffect(pager, positions) {
        snapshotFlow { settled().takeIf { active.value && !pager.isScrollInProgress } }.collect { measured ->
            if (measured != null && active.value && !pager.isScrollInProgress && measured == settled()) {
                report(measured.first, measured.second)
            }
        }
    }
}

@OptIn(FlowPreview::class, ExperimentalFoundationApi::class)
@Composable
private fun ContinuousPages(
    count: Int,
    initialPage: Int,
    navigationKey: Any,
    navigationRequest: Long,
    initial: PageViewport?,
    ratios: Map<Int, Float>,
    positions: Map<Int, PageViewport>,
    onPosition: (Int, PageViewport) -> Unit,
    modifier: Modifier,
    pageSpacingDp: Int,
    maxPageHeightScreens: Int?,
    initialScrollOffsetPx: Int?,
    initialViewportKey: Any?,
    callbacks: (Int) -> FixedPageCallbacks,
    content: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit,
) {
    val cacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = .5f, behindFraction = .25f) }
    val list = rememberLazyListState(initialPage.coerceIn(0, count - 1))
    val scope = rememberCoroutineScope()
    val active = fixedPageLifecycle { scope.launch { list.stopScroll(MutatePriority.PreventUserInput) } }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val requestedPage = remember(navigationKey, navigationRequest) { initialPage.coerceIn(0, count - 1) }
    val requestedViewport = remember(navigationKey, navigationRequest, initialViewportKey) { initial }
    val visiblePageZoomed by remember(list, positions) {
        derivedStateOf { list.layoutInfo.visibleItemsInfo.any { (positions[it.index]?.zoom ?: 1f) > 1.01f } }
    }
    var restored by remember(navigationKey, navigationRequest, initialViewportKey) { mutableStateOf(false) }
    LaunchedEffect(navigationKey, navigationRequest, initialViewportKey) {
        list.scrollToItem(requestedPage)
        restored = false
    }
    BoxWithConstraints(
        modifier.clipToBounds(),
    ) {
        val heights = { index: Int ->
            continuousPageHeight(maxWidth, maxHeight, 1f, ratios[index], maxPageHeightScreens)
        }
        LaunchedEffect(
            navigationKey,
            navigationRequest,
            initialViewportKey,
            ratios[requestedPage],
            positions[requestedPage] != null,
            maxWidth,
            maxHeight,
        ) {
            if (!restored && ratios[requestedPage] != null && positions[requestedPage] != null) {
                val height = with(density) { heights(requestedPage).toPx() }
                val viewport = with(density) { maxHeight.toPx() }
                val offset = initialContinuousOffset(
                    requestedViewport,
                    height,
                    viewport,
                    requestedPage == count - 1,
                    initialScrollOffsetPx,
                )
                list.scrollToItem(requestedPage, offset)
                restored = true
            }
        }
        LaunchedEffect(list, navigationKey, restored) {
            snapshotFlow {
                if (!active.value || !restored || list.isScrollInProgress) {
                    null
                } else {
                    continuousPagePosition(list.layoutInfo, positions, ratios)
                }
            }.distinctUntilChanged().debounce(180).collect {
                it?.let { (index, position) -> onPosition(index, position) }
            }
        }
        LazyColumn(
            state = list,
            cacheWindow = cacheWindow,
            contentPadding = PaddingValues(bottom = (maxHeight - heights(count - 1)).coerceAtLeast(0.dp)),
            verticalArrangement = Arrangement.spacedBy(pageSpacingDp.dp),
            modifier = Modifier.fillMaxSize().then(
                if (restored && active.value) Modifier.testTag("fixed-continuous-ready") else Modifier,
            ),
            // Initial PDF raster/geometry may arrive after composition. Do not accept a user
            // scroll that would then be overwritten by the pending initial anchor restore.
            userScrollEnabled = restored && active.value && !visiblePageZoomed,
        ) {
            items(count, key = { it }) { index ->
                Box(Modifier.fillMaxWidth().height(heights(index))) {
                    val events = remember(index, navigationKey) { callbacks(index) }
                    events.initialViewport = continuousSurfaceViewport(
                        requestedViewport.takeIf { index == requestedPage },
                        with(density) { heights(index).toPx() },
                        with(density) { this@BoxWithConstraints.maxHeight.toPx() },
                        index == count - 1,
                    )
                    FixedPageCallbackLifetime(events)
                    content(index, true, events)
                }
            }
        }
    }
}

private fun initialContinuousOffset(
    viewport: PageViewport?,
    height: Float,
    container: Float,
    last: Boolean,
    legacyOffset: Int?,
): Int = if (viewport == null && legacyOffset != null) {
    legacyOffset.coerceAtLeast(0)
} else {
    continuousScrollOffset(viewport, height, container, last)
}

@Composable
private fun FixedPageNavigation(
    pager: PagerState,
    initialPage: Int,
    navigationKey: Any,
    navigationRequest: Long,
    effect: ReaderPageTurnEffect,
    duration: Int,
) {
    LaunchedEffect(navigationKey, navigationRequest) {
        val target = initialPage.coerceIn(0, pager.pageCount - 1)
        if (pager.currentPage != target) {
            if (duration == 0 || effect == ReaderPageTurnEffect.NONE) {
                pager.scrollToPage(target)
            } else {
                withContext(ReaderMotionTiming) {
                    pager.animateScrollToPage(target, animationSpec = tween(duration))
                }
            }
        }
    }
}

private fun Modifier.pagePresentation(effect: ReaderPageTurnEffect, offset: Float): Modifier {
    if (effect == ReaderPageTurnEffect.SLIDE) return this
    val progress = abs(offset).coerceIn(0f, 1f)
    return graphicsLayer {
        translationX = offset * size.width
        if (effect == ReaderPageTurnEffect.COVER && offset < 0) translationX = 0f
        alpha = when (effect) {
            ReaderPageTurnEffect.FADE -> 1f - progress
            ReaderPageTurnEffect.NONE -> if (progress < 0.5f) 1f else 0f
            else -> 1f
        }
    }.zIndex(
        if (effect == ReaderPageTurnEffect.COVER) {
            if (offset < 0) 1f else 0f
        } else if (offset >= 0) {
            1f
        } else {
            0f
        },
    )
}
