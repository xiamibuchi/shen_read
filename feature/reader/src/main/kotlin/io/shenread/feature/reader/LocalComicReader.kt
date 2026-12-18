package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.comic.*
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The archive stays lazy: only visible pages are prepared, and placeholders never commit progress. */
@Composable
internal fun LocalComicReader(content: ChapterContent, viewModel: ReaderViewModel) {
    val origin = requireNotNull(content.body.fixedPage())
    val jump by viewModel.bodyJump.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val resolved by viewModel.settingsResolved.collectAsStateWithLifecycle()
    val rules by viewModel.comicPages.rules.collectAsStateWithLifecycle()
    if (!resolved || rules == null) {
        LoadingContent()
        return
    }
    val comic = settings.toComicReaderSettings().copy(spreadMode = rules?.defaultMode ?: settings.comicSpreadMode)
    val pages = remember(origin.revision, origin.count) {
        List(origin.count) { ComicPage(comicLocalPageIdentity(origin.revision, it), "archive-page:$it") }
    }
    val prepared = remember(origin.revision, jump) { mutableStateMapOf<ComicPanel, ChapterContent>() }
    val loads = remember(origin.revision, jump) { Semaphore(comic.maxConcurrentLoads) }
    val initial = remember(origin.revision, jump) {
        val index = viewModel.fixedPageNavigationTarget() ?: origin.index
        ComicProgress(0, index, viewport = viewModel.bodyPosition(index)?.viewport)
    }
    val display by viewModel.comicReading.display.collectAsStateWithLifecycle()
    val preview by viewModel.comicPages.preview.collectAsStateWithLifecycle()
    val chapters by viewModel.chapters.collectAsStateWithLifecycle()
    val followingChapter = chapters.any { it.index > content.chapter.index }
    val precedingChapter = chapters.any { it.index < content.chapter.index }
    fun stepComic(forward: Boolean): Boolean {
        val current = display ?: return true
        if (if (forward) current.canNext else current.canPrevious) {
            viewModel.comicReading.turn(forward)
            return true
        }
        if (forward && followingChapter) {
            viewModel.onRequestNextChapter()
            return true
        }
        if (!forward && precedingChapter) {
            viewModel.onRequestPreviousChapter()
            return true
        }
        return false
    }
    ReaderPageTurnSource(
        next = { stepComic(forward = true) },
        previous = { stepComic(forward = false) },
        canNext = { display == null || display?.canNext == true || followingChapter },
        paused = { preview != null },
    )
    Box(Modifier.fillMaxSize().windowInsetsPadding(LocalReaderInsets.current)) {
        LocalComicPages(content, viewModel, comic, pages, prepared, loads, initial)
    }
}

@Composable
private fun LocalComicPages(
    content: ChapterContent,
    viewModel: ReaderViewModel,
    comic: ComicReaderSettings,
    pages: List<ComicPage>,
    prepared: MutableMap<ComicPanel, ChapterContent>,
    loads: Semaphore,
    initial: ComicProgress,
) {
    val origin = requireNotNull(content.body.fixedPage())
    val jump by viewModel.bodyJump.collectAsStateWithLifecycle()
    val navigation by viewModel.comicReading.navigation.collectAsStateWithLifecycle()
    val rules by viewModel.comicPages.rules.collectAsStateWithLifecycle()
    val preview by viewModel.comicPages.preview.collectAsStateWithLifecycle()
    ComicPageReaderHost(
        pages,
        0,
        initial,
        origin.revision to jump,
        comic,
        onPosition = { progress ->
            prepared.entries.firstOrNull { it.key.sourceIndex == progress.itemIndex }?.value?.let {
                viewModel.settleFixedPage(it, progress.viewport ?: PageViewport(), jump)
            }
        },
        modifier = Modifier.fillMaxSize(),
        navigation = navigation,
        onDisplay = {
            if (viewModel.bodyJump.value == jump) {
                viewModel.comicReading.presented(it)
                viewModel.comicPages.presented(pages[it.progress.itemIndex].id)
            }
        },
        pageRules = rules?.pages.orEmpty(),
        previewPageId = preview,
        onClosePreview = viewModel.comicPages::closeWhole,
    ) { index, page, layout, callbacks ->
        val panel = ComicPanel(index, page.part)
        var retry by remember(index) { mutableIntStateOf(0) }
        val pageLoad = LocalComicPageLoad.current
        val loaded by produceState<Result<ChapterContent>?>(null, index, origin.revision, jump, retry, pageLoad) {
            value = runCatching {
                pageLoad?.run { viewModel.prepareFixedPage(index) }
                    ?: loads.withPermit { viewModel.prepareFixedPage(index) }
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
            }
        }
        val result = loaded
        DisposableEffect(panel, result) {
            result?.getOrNull()?.let { prepared[panel] = it }
            onDispose { prepared.remove(panel) }
        }
        when {
            result == null -> LoadingContent()

            result.isFailure -> ErrorContent("页面加载失败，请重试", onRetry = { retry++ })

            else -> {
                val body = result.getOrThrow().body as ChapterBody.Images
                val description = "第 ${index + 1} 页"
                val url = body.urls.single()
                val pageSettings = comic.copy(layout = layout, smartCrop = comic.smartCrop && preview != page.id)
                ComicLocalPageSurface(
                    url,
                    description,
                    page,
                    pageSettings,
                    callbacks,
                    Modifier.fillMaxSize(),
                    onOpenImage = rememberLocalImageAction(url, description),
                )
            }
        }
    }
}
