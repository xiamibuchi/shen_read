package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.*

/** Two actual page surfaces; a spread is never rasterized or decoded as one oversized image. */
@Composable
internal fun AdaptiveFixedPages(
    count: Int,
    initialPage: Int,
    navigationKey: Any,
    effect: ReaderPageTurnEffect,
    duration: Int,
    viewport: PageViewport?,
    onPosition: (Int, PageViewport) -> Unit,
    modifier: Modifier,
    request: Long,
    mode: ReaderColumnMode,
    onColumnsChanged: (Int) -> Unit,
    turnLimiter: ReaderTurnLimiter,
    content: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    Box(modifier.onSizeChanged { size = it }) {
        if (size.width <= 0 || size.height <= 0) return@Box
        val columns =
            readerColumns(
                mode,
                size.width / density.density,
                size.height / density.density,
                0f,
                0f,
                effect == ReaderPageTurnEffect.SCROLL,
            )
        LaunchedEffect(columns) { onColumnsChanged(columns) }
        val focusedPages = remember(navigationKey, columns, request) { mutableStateMapOf<Int, Int>() }
        key(columns) {
            FixedPageReaderHost(
                pageCount = (count + columns - 1) / columns,
                initialPage = initialPage / columns,
                navigationKey = navigationKey,
                navigationRequest = request,
                effect = effect,
                durationMs = duration,
                turnLimiter = turnLimiter,
                initialViewport = viewport,
                onPosition = { group, position ->
                    onPosition(focusedPages[group] ?: (group * columns), position)
                },
                modifier = Modifier.fillMaxSize().testTag("fixed-columns-" + columns),
            ) { group, continuous, callbacks ->
                DisposableEffect(group) { onDispose { focusedPages.remove(group) } }
                if (columns == 1) {
                    content(group, continuous, callbacks)
                } else {
                    key(request) {
                        FixedSpreadPages(
                            group * columns,
                            count,
                            initialPage,
                            navigationKey,
                            callbacks,
                            { focusedPages[group] = it },
                            content,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FixedSpreadPages(
    first: Int,
    count: Int,
    initialPage: Int,
    key: Any,
    group: FixedPageCallbacks,
    focus: (Int) -> Unit,
    content: @Composable (Int, Boolean, FixedPageCallbacks) -> Unit,
) {
    val pages = (first..minOf(first + 1, count - 1)).toList()
    val positions = remember(first, key) { mutableStateMapOf<Int, PageViewport>() }
    var focused by remember(first, key) { mutableIntStateOf(initialPage.takeIf { it in pages } ?: first) }
    val reportFocus by rememberUpdatedState(focus)
    LaunchedEffect(focused, positions.toMap()) {
        if (pages.all { positions[it] != null }) {
            reportFocus(focused)
            positions[focused]?.let(group.onPosition)
        }
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        pages.forEach { index ->
            Box(Modifier.weight(1f).fillMaxHeight().testTag("fixed-spread-page-" + index)) {
                val callbacks = remember(index, key) {
                    spreadCallbacks(index, positions, group) { focused = index }
                }
                FixedPageCallbackLifetime(callbacks)
                content(index, false, callbacks)
            }
        }
        if (pages.size == 1) Spacer(Modifier.weight(1f))
    }
}

private fun spreadCallbacks(
    index: Int,
    positions: MutableMap<Int, PageViewport>,
    group: FixedPageCallbacks,
    focus: () -> Unit,
): FixedPageCallbacks {
    var active = true
    return FixedPageCallbacks(
        onPosition = { position ->
            if (active) {
                val previous = positions.put(index, position)
                if (previous != null && previous != position) focus()
            }
        },
        onAspectRatio = group.onAspectRatio,
        onDisposed = {
            active = false
            positions.remove(index)
        },
    )
}
