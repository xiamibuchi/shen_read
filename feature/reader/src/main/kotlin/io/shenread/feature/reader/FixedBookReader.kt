package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ComicLayoutMode
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.ui.component.ErrorContent
import io.shenread.core.ui.component.FixedPageCallbacks
import io.shenread.core.ui.component.FixedPageReaderHost
import io.shenread.core.ui.component.LoadingContent
import kotlinx.coroutines.CancellationException

/** A single host survives settled-page commits; only explicit navigation resets its scroll/pager. */
@Composable
internal fun FixedBookReader(
    content: ChapterContent,
    viewModel: ReaderViewModel,
    onOpenToc: () -> Unit,
    onMore: () -> Unit,
    showLegacyControls: Boolean = true,
) {
    val page = requireNotNull(content.body.fixedPage())
    val jump by viewModel.bodyJump.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val settingsResolved by viewModel.settingsResolved.collectAsStateWithLifecycle()
    if (!settingsResolved) {
        LoadingContent()
        return
    }
    val comicLayout = if (content.body is ChapterBody.Images) settings.comicLayout else null
    val fixedEffect = fixedBookPageTurnEffect(comicLayout, settings.pageTurnEffect)
    val pageSpacingDp = if (comicLayout == ComicLayoutMode.CONTINUOUS_PAGES) settings.comicPageSpacingDp else 0
    val modePolicy = remember { FixedPageModePolicy() }
    val fitOnEntry =
        remember(jump, fixedEffect == io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL) {
            modePolicy.fitOnEntry(fixedEffect)
        }
    var requested by remember(jump) { mutableIntStateOf(viewModel.fixedPageNavigationTarget() ?: page.index) }
    var command by remember(jump) { mutableLongStateOf(0) }
    val turnLimiter = remember(jump) { ReaderTurnLimiter() }
    val prepared = remember(jump) { mutableStateMapOf<Int, ChapterContent>() }
    val saved = remember(jump) { viewModel.bodyPosition(page.index)?.viewport }
    var positionedPage by remember(jump) { mutableIntStateOf(viewModel.fixedPageNavigationTarget() ?: page.index) }
    var positionedViewport by remember(jump) { mutableStateOf(saved) }
    var columns by remember { mutableIntStateOf(1) }
    val chrome = LocalReaderChrome.current
    val onComicTap: (() -> Unit)? = if (showLegacyControls) {
        null
    } else {
        { chrome.visible = !chrome.visible }
    }
    FixedPageTurns(viewModel, page, content.chapter.index, requested, columns, turnLimiter) {
        requested = it
        command++
    }
    io.shenread.core.pdf.PdfDocumentScope((content.body as? ChapterBody.Pdf)?.path, page.revision) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(LocalReaderInsets.current)) {
            if (showLegacyControls) FixedBookHeader(content.chapter.title, onOpenToc, onMore)
            key(jump, fixedEffect == io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL) {
                FixedPageReaderHost(
                    pageCount = page.count,
                    initialPage = requested,
                    navigationKey = jump,
                    navigationRequest = command,
                    effect = fixedEffect,
                    durationMs = settings.pageTurnDurationMs,
                    turnLimiter = turnLimiter,
                    columnMode = settings.columnMode,
                    onColumnsChanged = { columns = it },
                    initialViewport = modePolicy.entryViewport(
                        positionedViewport.takeIf { requested == positionedPage },
                        fitOnEntry,
                    ),
                    vertical = comicLayout == ComicLayoutMode.VERTICAL_PAGED,
                    pageSpacingDp = pageSpacingDp,
                    onPosition = { index, viewport ->
                        prepared[index]?.let {
                            requested = index
                            positionedPage = index
                            positionedViewport = viewport
                            modePolicy.markDisplayed(fixedEffect)
                            viewModel.settleFixedPage(it, viewport, jump)
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                ) { index, continuous, callbacks ->
                    PreparedFixedPage(index, page, jump, viewModel, prepared) { loaded ->
                        val initial =
                            if (continuous) callbacks.initialViewport else viewModel.bodyPosition(index)?.viewport
                        FixedBookPage(
                            loaded,
                            initial,
                            jump,
                            callbacks,
                            initial.takeIf { continuous },
                            onComicTap = onComicTap,
                            webtoon = comicLayout == ComicLayoutMode.WEBTOON,
                        )
                    }
                }
            }
            if (showLegacyControls) {
                FixedBookControls(page.copy(index = requested.coerceIn(0, page.count - 1)), columns, turnLimiter) {
                    requested = it
                    command++
                }
            }
        }
    }
}

private fun fixedBookPageTurnEffect(layout: ComicLayoutMode?, fallback: ReaderPageTurnEffect) = when (layout) {
    // Vertical paging must retain snapping instead of taking the continuous-scroll branch.
    ComicLayoutMode.VERTICAL_PAGED -> ReaderPageTurnEffect.SLIDE

    ComicLayoutMode.CONTINUOUS_PAGES, ComicLayoutMode.WEBTOON -> ReaderPageTurnEffect.SCROLL

    else -> fallback
}

@Composable
private fun FixedBookHeader(title: String, onOpenToc: () -> Unit, onMore: () -> Unit) {
    val pageTurns = LocalReaderPageTurn.current?.takeIf { it.supported }
    Row(Modifier.fillMaxWidth()) {
        TextButton(onClick = onOpenToc) { Text("目录") }
        Text(title, Modifier.weight(1f), maxLines = 2)
        pageTurns?.let { turns ->
            TextButton(onClick = {
                if (turns.autoTurn) turns.openSettings() else turns.startAutoTurn()
            }) { Text("自动翻页") }
        }
        TextButton(onClick = onMore) { Text("更多") }
    }
}

@Composable
private fun PreparedFixedPage(
    index: Int,
    origin: LocalPage,
    jump: Long,
    viewModel: ReaderViewModel,
    prepared: MutableMap<Int, ChapterContent>,
    draw: @Composable (ChapterContent) -> Unit,
) {
    var retry by remember(index, jump) { mutableIntStateOf(0) }
    val result by produceState<Result<ChapterContent>?>(null, index, origin.revision, jump, retry) {
        value = runCatching { viewModel.prepareFixedPage(index) }
            .onFailure { if (it is CancellationException) throw it }
    }
    DisposableEffect(index, jump, result) {
        result?.getOrNull()?.let { prepared[index] = it }
        onDispose { prepared.remove(index) }
    }
    val value = result
    when {
        value == null -> LoadingContent()
        value.isFailure -> ErrorContent(value.exceptionOrNull()?.message ?: "页面加载失败，请重试", onRetry = { retry++ })
        else -> draw(value.getOrThrow())
    }
}

@Composable
private fun FixedBookPage(
    loaded: ChapterContent,
    initial: PageViewport?,
    jump: Long,
    callbacks: FixedPageCallbacks,
    initialViewportKey: PageViewport?,
    onComicTap: (() -> Unit)?,
    webtoon: Boolean,
) {
    val target = requireNotNull(loaded.body.fixedPage())
    when (val body = loaded.body) {
        is ChapterBody.Pdf -> io.shenread.core.pdf.PdfPageSurface(
            body.path, target, initial, callbacks.onPosition, Modifier.fillMaxSize(),
            resetKey = jump,
            onAspectRatio = callbacks.onAspectRatio,
            allowParentNavigation = true,
            initialViewportKey = initialViewportKey,
        )

        is ChapterBody.Images -> if (webtoon) {
            io.shenread.core.ui.component.LocalWebtoonPageSurface(
                body.urls.single(),
                "第 ${target.index + 1} 页",
                callbacks.onAspectRatio,
                Modifier.fillMaxSize(),
            )
        } else {
            io.shenread.core.ui.component.LocalPageSurface(
                body.urls.single(),
                "第 ${target.index + 1} 页",
                initial,
                callbacks.onPosition,
                Modifier.fillMaxSize(),
                onAspectRatio = callbacks.onAspectRatio,
                // ReaderViewport owns the single-tap chrome gesture; disable the image action tap
                // for comic pages while keeping the default long-press image actions.
                onTap = onComicTap?.let { {} },
            )
        }

        else -> Unit
    }
}

@Composable
private fun FixedBookControls(
    page: LocalPage,
    columns: Int,
    turnLimiter: ReaderTurnLimiter,
    onRequest: (Int) -> Unit,
) {
    val onNavigate: (Int) -> Unit = { index ->
        if (turnLimiter.acquire() != null) onRequest(index)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = {
            onNavigate(((page.index / columns - 1) * columns).coerceAtLeast(0))
        }, enabled = page.index / columns > 0) {
            Text("上一页")
        }
        Text(
            if (columns == 1) {
                "${page.index + 1} / ${page.count}"
            } else {
                val first = page.index / columns * columns
                "${first + 1}–${minOf(first + columns, page.count)} / ${page.count}"
            },
        )
        TextButton(
            onClick = {
                onNavigate(((page.index / columns + 1) * columns).coerceAtMost(page.count - 1))
            },
            enabled = (page.index / columns + 1) * columns < page.count,
        ) { Text("下一页") }
    }
}

/** Auto turn and volume keys follow the bottom controls, then continue with the next chapter. */
@Composable
private fun FixedPageTurns(
    viewModel: ReaderViewModel,
    page: LocalPage,
    chapterIndex: Int,
    requested: Int,
    columns: Int,
    turnLimiter: ReaderTurnLimiter,
    onNavigate: (Int) -> Unit,
) {
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val step = if (columns > 1) columns else 1
    fun target(forward: Boolean): Int = if (forward) (requested / step + 1) * step else (requested / step - 1) * step
    fun canTurn(forward: Boolean): Boolean = if (forward) {
        target(true) < page.count || chapters.any { it.index > chapterIndex }
    } else {
        target(false) >= 0 || chapters.any { it.index < chapterIndex }
    }
    fun turnPage(forward: Boolean): Boolean {
        if (!canTurn(forward)) return false
        val next = target(forward)
        if (next !in 0 until page.count) {
            if (forward) {
                viewModel.onRequestNextChapter()
            } else {
                viewModel.onRequestPreviousChapter()
            }
        } else if (turnLimiter.acquire() != null) {
            onNavigate(next)
        }
        return true
    }
    ReaderPageTurnSource(
        next = { turnPage(forward = true) },
        previous = { turnPage(forward = false) },
        canNext = { canTurn(forward = true) },
    )
}
