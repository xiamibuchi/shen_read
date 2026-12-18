@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.core.epub

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.compose.AndroidFragment
import io.shenread.core.common.animation.ReaderRetryBackoff
import io.shenread.core.common.flow.throttleLatest
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.resolvedBackground
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Each lazy item reuses a real Readium resource renderer; resources are not flattened or merged. */
@OptIn(FlowPreview::class, ExperimentalFoundationApi::class)
@Composable
internal fun EpubContinuousSurface(
    session: ReadiumSession,
    initial: EpubLocation?,
    settings: ReaderSettings,
    resources: EpubAppearanceResources,
    onLocation: (EpubLocation) -> Unit,
    modifier: Modifier,
    onLookup: ((String) -> Unit)?,
    onEdit: ((EpubLocation) -> Unit)?,
    onRenderState: (EpubRenderState) -> Unit = {},
) {
    val order = session.renderOrder
    val navigation = remember(session) {
        EpubScrollNavigation(initial ?: session.metadata.readingOrder.first()) { target ->
            session.metadata.readingOrder.any {
                it.href.substringBefore('#') ==
                    target.href.substringBefore('#')
            }
        }
    }
    val publish by rememberUpdatedState(onLocation)
    val scope = rememberCoroutineScope()
    val request = navigation.request
    fun index(location: EpubLocation) = scrollResourceIndex(order, session.renderLocation(location))
    val cacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = .4f, behindFraction = .15f) }
    val list = rememberLazyListState(index(request.location))
    val resourceRetries = remember(session) { mutableMapOf<Int, () -> Unit>() }
    val (outerDrag, nestedScroll) = rememberEpubEdgeGestures(list, resourceRetries)
    val hosts = remember(session) { mutableMapOf<Int, EpubScrollResourceFragment>() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val contentSettings = settings.epubContinuousContentSettings()
    val layoutSettings = contentSettings.epubContinuousLayoutSettings()
    val heights =
        remember(session, layoutSettings, session.textScale, resources.font, size) { mutableStateMapOf<Int, Int>() }
    var readySerial by remember { mutableIntStateOf(0) }
    var anchor by remember(request.serial, layoutSettings, session.textScale, resources.font, size) {
        mutableStateOf<EpubLocation?>(if (request.serial == 0L) navigation.location else request.location)
    }
    val reloadVersions = remember(session) { mutableStateMapOf<Int, Int>() }
    val jump = rememberFixedEpubJump(
        navigation,
        list,
        anchor,
        onClear = { anchor = null },
        onReload = { target ->
            val at = index(target)
            reloadVersions[at] = (reloadVersions[at] ?: 0) + 1
        },
        onRenderState,
    )
    val note by session.note.collectAsState()
    val image by session.image.collectAsState()
    val blocked = note != null || image != null
    val density = LocalDensity.current
    val capture by rememberUpdatedState {
        captureFixedViewport(session, navigation, list, hosts, jump.isReady(anchor), blocked)
    }
    DisposableEffect(session, navigation, outerDrag) {
        session.continuous = navigation
        navigation.capture = { capture() }
        navigation.scroll =
            { forward ->
                scrollContinuous(forward, hosts[list.firstVisibleItemIndex], scope, list, size.height)
            }
        navigation.stop = {
            outerDrag.cancel()
            hosts.values.forEach { it.stopScrolling() }
            scope.launch { list.stopScroll() }
        }
        onDispose {
            outerDrag.cancel()
            navigation.scroll = null
            navigation.stop = null
            navigation.capture = null
            if (session.continuous === navigation) session.continuous = null
        }
    }
    LaunchedEffect(contentSettings, resources) { session.resources(contentSettings, resources) }
    LaunchedEffect(blocked, anchor != null) {
        if (blocked || anchor != null) navigation.stop?.invoke()
    }
    EpubContinuousPositions(
        session, navigation, list, hosts, heights, anchor, readySerial, size,
        blocked = blocked, publish = { publish(it) }, anchored = {
            jump.restored()
            anchor = null
        },
    )
    Box(modifier.onSizeChanged { size = it }) {
        if (size.width <= 0 || size.height <= 0) return@Box
        val ready = jump.isReady(anchor)
        val canScroll = ready && !blocked
        LazyColumn(
            state = list,
            cacheWindow = cacheWindow,
            contentPadding = PaddingValues(
                bottom = with(density) {
                    (size.height - (heights[order.lastIndex] ?: size.height)).coerceAtLeast(0).toDp()
                },
            ),
            userScrollEnabled = canScroll,
            modifier = Modifier.fillMaxSize().nestedScroll(nestedScroll)
                .testTag(epubContinuousTestTag(ready)),
        ) {
            items(order.size, key = { order[it].href }) { at ->
                val height = heights[at] ?: size.height
                EpubResourceVisibility(
                    list,
                    at,
                    Modifier.fillMaxWidth().height(with(density) { height.toDp() }),
                    warmNext = canScroll,
                    loadingColor = Color(settings.resolvedBackground().textArgb),
                    reloadVersion = reloadVersions[at] ?: 0,
                    registerRetry = { retry ->
                        resourceRetries.compute(at) { _, _ -> retry }
                    },
                ) { resourceReady ->
                    var boundHost by remember { mutableStateOf<EpubScrollResourceFragment?>(null) }
                    AndroidFragment<EpubScrollResourceFragment>(
                        modifier = Modifier.fillMaxSize()
                            .testTag("epub-scroll-resource-" + at),
                        maxLifecycle = epubRenderMaxLifecycle(),
                        onUpdate = { boundHost = it },
                    )
                    // AndroidFragment's onUpdate runs on creation, not on each settings update.
                    SideEffect {
                        boundHost?.takeIf { it.view != null }?.let { host ->
                            hosts[at] = host
                            host.bind(
                                session,
                                at,
                                contentSettings,
                                resources,
                                size.width,
                                size.height,
                                onLookup,
                                onEdit,
                                outerDrag,
                                { actual ->
                                    heights[at] = actual
                                    readySerial++
                                    resourceReady()
                                },
                                onScroll = {
                                    scope.launch {
                                        publishInnerScroll(
                                            session,
                                            navigation,
                                            hosts[at],
                                            order[at],
                                            allowed = { anchor == null && !blocked },
                                            publish = { publish(it) },
                                        )
                                    }
                                },
                            ) { hosts.remove(at, host) }
                        }
                    }
                }
            }
        }
    }
}

private fun captureFixedViewport(
    session: ReadiumSession,
    navigation: EpubScrollNavigation,
    list: androidx.compose.foundation.lazy.LazyListState,
    hosts: Map<Int, EpubScrollResourceFragment>,
    ready: Boolean,
    blocked: Boolean,
): EpubLocation? {
    if (!ready || blocked) return null
    val index = list.firstVisibleItemIndex
    val base = session.renderOrder.getOrNull(index) ?: return null
    val host = hosts[index]?.takeIf { it.ready } ?: return null
    val located = host.viewportLocation(host.absoluteTop(list.firstVisibleItemScrollOffset), base)
    val previous = session.renderLocation(navigation.location)
    return if (located.href == previous.href && located.progression == previous.progression) {
        navigation.location
    } else {
        session.originalLocation(located).copy(totalProgression = located.totalProgression)
    }
}

@Composable
private fun rememberEpubEdgeGestures(
    list: androidx.compose.foundation.lazy.LazyListState,
    retries: Map<Int, () -> Unit>,
): Pair<EpubContinuousDrag, NestedScrollConnection> {
    val scope = rememberCoroutineScope()
    val fling = ScrollableDefaults.flingBehavior()
    return remember(scope, list, fling, retries) {
        val retryVisible: () -> Unit = {
            list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { retries[it]?.invoke() }
        }
        val drag = EpubContinuousDrag(scope, list, fling, retryVisible)
        val connection = object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && consumed.y + available.y < 0) retryVisible()
                return Offset.Zero
            }
        }
        drag to connection
    }
}

private fun epubContinuousTestTag(ready: Boolean) = if (ready) "epub-continuous-ready" else "epub-continuous-loading"

private class FixedEpubJump {
    var hasRendered by mutableStateOf(false)
        private set
    var lastViewport = 0 to 0
    val backoff = ReaderRetryBackoff()

    fun isReady(anchor: EpubLocation?) = anchor == null && hasRendered

    fun restored() {
        hasRendered = true
        backoff.reset()
    }
}

@Composable
private fun rememberFixedEpubJump(
    navigation: EpubScrollNavigation,
    list: androidx.compose.foundation.lazy.LazyListState,
    anchor: EpubLocation?,
    onClear: () -> Unit,
    onReload: (EpubLocation) -> Unit,
    report: (EpubRenderState) -> Unit,
): FixedEpubJump {
    val jump = remember(navigation) { FixedEpubJump() }
    val scope = rememberCoroutineScope()
    val request = navigation.request
    var failed by remember(request.serial) { mutableStateOf<EpubLocation?>(null) }
    var retryJob by remember(request.serial) { mutableStateOf<Job?>(null) }
    val reload by rememberUpdatedState(onReload)
    val retry: () -> Unit = remember(request.serial) {
        {
            val target = failed
            if (target != null && retryJob?.isActive != true) {
                retryJob = scope.launch {
                    delay(jump.backoff.remainingMillis())
                    if (navigation.request.serial == request.serial) {
                        failed = null
                        reload(target)
                        navigation.go(target, request.highlight)
                    }
                }
            }
        }
    }
    SideEffect {
        navigation.intercept = { target, highlight ->
            val sameTarget = target == request.location && request.highlight == highlight
            val retrySameTarget = sameTarget && failed != null
            if (retrySameTarget) retry()
            retrySameTarget || (sameTarget && anchor != null && jump.hasRendered)
        }
        report(fixedEpubRenderState(anchor, failed, jump.hasRendered, retry))
    }
    DisposableEffect(navigation) { onDispose { navigation.intercept = null } }
    LaunchedEffect(request.location) { jump.backoff.reset() }
    LaunchedEffect(request.serial, anchor) {
        if (anchor == null) {
            if (jump.hasRendered) {
                snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
                    .collect { jump.lastViewport = it }
            }
        } else {
            delay(EPUB_CHAPTER_TIMEOUT_MS)
            jump.backoff.failed()
            failed = anchor
            onClear()
            if (jump.hasRendered) list.scrollToItem(jump.lastViewport.first, jump.lastViewport.second)
        }
    }
    return jump
}

private fun fixedEpubRenderState(
    anchor: EpubLocation?,
    failed: EpubLocation?,
    hasRendered: Boolean,
    retry: () -> Unit,
): EpubRenderState = when {
    failed != null && hasRendered -> EpubRenderState.ChapterNotice("章节加载超时", retry)
    failed != null -> EpubRenderState.Error("章节加载超时", retry)
    anchor == null -> EpubRenderState.Ready
    hasRendered -> EpubRenderState.ChapterNotice("正在打开目标章节…")
    else -> EpubRenderState.Loading
}

@Composable
private fun EpubResourceVisibility(
    list: androidx.compose.foundation.lazy.LazyListState,
    at: Int,
    modifier: Modifier,
    warmNext: Boolean,
    loadingColor: Color,
    reloadVersion: Int,
    registerRetry: (retry: (() -> Unit)?) -> Unit,
    content: @Composable (() -> Unit) -> Unit,
) {
    val visible by remember(list, at) {
        derivedStateOf {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.any {
                it.index == at && it.offset < layout.viewportEndOffset &&
                    it.offset.toLong() + it.size > layout.viewportStartOffset
            }
        }
    }
    val adjacent by remember(list, at, warmNext) {
        derivedStateOf {
            warmNext && list.isScrollInProgress &&
                list.layoutInfo.warmScrollResource(list.lastScrolledBackward) == at
        }
    }
    Box(modifier) {
        if (visible || adjacent) {
            EpubResourceLoad(visible, loadingColor, reloadVersion, registerRetry, content)
        }
    }
}

@Composable
private fun BoxScope.EpubResourceLoad(
    visible: Boolean,
    color: Color,
    reloadVersion: Int,
    registerRetry: (retry: (() -> Unit)?) -> Unit,
    content: @Composable (() -> Unit) -> Unit,
) {
    val backoff = remember { ReaderRetryBackoff() }
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var retry by remember { mutableStateOf<Job?>(null) }
    var ready by remember(version, reloadVersion) { mutableStateOf(false) }
    var failed by remember(version, reloadVersion) { mutableStateOf(false) }
    fun retryResource(waitForBackoff: Boolean) {
        if (!failed || retry?.isActive == true) return
        val wait = backoff.remainingMillis()
        if (wait > 0 && !waitForBackoff) return
        retry = scope.launch {
            failed = false
            delay(wait)
            version++
        }
    }
    DisposableEffect(Unit) { onDispose { registerRetry(null) } }
    SideEffect { registerRetry(if (failed) ({ retryResource(false) }) else null) }
    LaunchedEffect(version, reloadVersion, ready) {
        if (!ready) {
            delay(EPUB_CHAPTER_TIMEOUT_MS)
            backoff.failed()
            failed = true
        }
    }
    key(version, reloadVersion) {
        content {
            retry?.cancel()
            backoff.reset()
            failed = false
            ready = true
        }
    }
    if (visible && !ready) {
        val label = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
        BasicText(
            if (failed) "页面加载失败 · 重试" else "正在加载…",
            if (failed) label.clickable { retryResource(true) } else label,
            style = TextStyle(color = color, fontSize = 14.sp),
        )
    }
}

private fun LazyListLayoutInfo.warmScrollResource(backward: Boolean): Int? {
    val threshold = (viewportEndOffset - viewportStartOffset) / 3
    val edge = if (backward) visibleItemsInfo.firstOrNull() else visibleItemsInfo.lastOrNull()
    if (edge == null) return null
    return if (backward && viewportStartOffset - edge.offset <= threshold) {
        edge.index - 1
    } else if (!backward && edge.offset.toLong() + edge.size - viewportEndOffset <= threshold) {
        edge.index + 1
    } else {
        null
    }
}

private fun scrollContinuous(
    forward: Boolean,
    host: EpubScrollResourceFragment?,
    scope: kotlinx.coroutines.CoroutineScope,
    list: androidx.compose.foundation.lazy.LazyListState,
    height: Int,
) {
    if (host?.turnWithinResource(forward) != true) {
        scope.launch(ContinuousReaderTiming) { list.animateScrollBy(height * .85f * if (forward) 1 else -1) }
    }
}

private object ContinuousReaderTiming : androidx.compose.ui.MotionDurationScale {
    override val scaleFactor: Float = 1f
}

private suspend fun publishInnerScroll(
    session: ReadiumSession,
    navigation: EpubScrollNavigation,
    host: EpubScrollResourceFragment?,
    base: EpubLocation,
    allowed: () -> Boolean,
    publish: (EpubLocation) -> Unit,
) {
    if (host == null || !allowed()) return
    val located = host.locationAt(0, base)
    val value = session.originalLocation(located).copy(totalProgression = located.totalProgression)
    if (allowed()) {
        session.navigator = host.navigator
        navigation.location = value
        publish(value)
    }
}

@OptIn(FlowPreview::class)
@Composable
private fun EpubContinuousPositions(
    session: ReadiumSession,
    navigation: EpubScrollNavigation,
    list: androidx.compose.foundation.lazy.LazyListState,
    hosts: Map<Int, EpubScrollResourceFragment>,
    heights: Map<Int, Int>,
    anchor: EpubLocation?,
    readySerial: Int,
    size: IntSize,
    blocked: Boolean,
    publish: (EpubLocation) -> Unit,
    anchored: () -> Unit,
) {
    var moved by remember(anchor != null) { mutableStateOf(false) }
    val turnOrigin = remember(anchor != null) { navigation.turnSerial }
    EpubContinuousAnchor(session, navigation, list, hosts, heights, anchor, readySerial, size, publish) {
        moved = false
        anchored()
    }
    LaunchedEffect(list, anchor == null) {
        snapshotFlow { list.isScrollInProgress }.collect { if (it && anchor == null) moved = true }
    }
    LaunchedEffect(list, anchor == null, !blocked, readySerial, navigation.turnSerial) {
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
            .distinctUntilChanged().throttleLatest(100).collect { (at, top) ->
                if (anchor != null || blocked) return@collect
                if (!moved && navigation.turnSerial == turnOrigin) return@collect
                val host = hosts[at]?.takeIf { it.ready } ?: return@collect
                val absoluteTop = host.absoluteTop(top)
                val located = host.locationAt(top, session.renderOrder[at])
                val value = session.originalLocation(located).copy(totalProgression = located.totalProgression)
                val unchanged = list.firstVisibleItemIndex == at &&
                    list.firstVisibleItemScrollOffset == top && host.absoluteTop(top) == absoluteTop
                if (anchor == null && !blocked && unchanged && hosts[at] === host) {
                    session.navigator = host.navigator
                    navigation.location = value
                    publish(value)
                }
            }
    }
}

private fun scrollResourceIndex(order: List<EpubLocation>, location: EpubLocation) = order.indexOfFirst {
    it.href.substringBefore('#') == location.href.substringBefore('#')
}.coerceAtLeast(0)

@Composable
private fun EpubContinuousAnchor(
    session: ReadiumSession,
    navigation: EpubScrollNavigation,
    list: androidx.compose.foundation.lazy.LazyListState,
    hosts: Map<Int, EpubScrollResourceFragment>,
    heights: Map<Int, Int>,
    anchor: EpubLocation?,
    readySerial: Int,
    size: IntSize,
    publish: (EpubLocation) -> Unit,
    anchored: () -> Unit,
) {
    LaunchedEffect(anchor, readySerial, size) {
        val target = anchor ?: return@LaunchedEffect
        val rendered = session.renderLocation(target)
        val at = scrollResourceIndex(session.renderOrder, rendered)
        val host = hosts[at]
        if (host?.ready != true || heights[at] == null) {
            list.scrollToItem(at)
        } else {
            list.scrollToItem(at, host.topOf(rendered))
            withFrameNanos { }
            session.navigator = host.navigator
            val location = target.copy(
                totalProgression = epubContinuousProgress(at, session.renderOrder.size, rendered.progression),
            )
            navigation.location = location
            if (navigation.request.highlight) session.highlightContinuous(target)
            publish(location)
            anchored()
        }
    }
}
