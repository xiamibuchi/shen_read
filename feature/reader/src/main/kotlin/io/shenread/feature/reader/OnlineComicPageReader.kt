package io.shenread.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.comic.ComicPage
import io.shenread.core.comic.ComicProgress
import io.shenread.core.comic.ComicReaderSettings
import io.shenread.core.comic.comicOnlinePageIdentity
import io.shenread.core.comic.toComicReaderSettings
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.isContinuous
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.ui.component.ComicPageReaderHost
import io.shenread.core.ui.component.ComicStripPageSurface
import io.shenread.core.ui.component.FixedPageCallbacks
import io.shenread.core.ui.component.LoadingContent

/** Chapter boundaries remain the existing chapter controls. Only successfully loaded pictures commit. */
@Composable
internal fun OnlineComicPageReader(
    body: ChapterBody.Images,
    content: ChapterContent,
    viewModel: ReaderViewModel,
    settings: ReaderSettings,
) {
    val jump by viewModel.bodyJump.collectAsStateWithLifecycle()
    val rules by viewModel.comicPages.rules.collectAsStateWithLifecycle()
    val preview by viewModel.comicPages.preview.collectAsStateWithLifecycle()
    if (rules == null) {
        LoadingContent()
        return
    }
    val comic = settings.toComicReaderSettings().copy(spreadMode = rules?.defaultMode ?: settings.comicSpreadMode)
    val saved = remember(content.chapter.bookId, content.chapter.index, jump) {
        viewModel.bodyPosition(content.chapter.index)
    }
    val navigation by viewModel.comicReading.navigation.collectAsStateWithLifecycle()
    val display by viewModel.comicReading.display.collectAsStateWithLifecycle()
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
    val pages = remember(body.urls, content.chapter.url, content.chapter.index) {
        body.urls.map { url ->
            ComicPage(comicOnlinePageIdentity(content.chapter.url ?: "chapter:${content.chapter.index}", url), url)
        }
    }
    Box(Modifier.fillMaxSize()) {
        key(jump) {
            ComicPageReaderHost(
                pages = pages,
                chapterIndex = content.chapter.index,
                initialProgress = saved?.let {
                    ComicProgress(
                        chapterIndex = content.chapter.index,
                        itemIndex = it.offset.toInt(),
                        offsetPx = it.offsetInChapter?.toInt()?.coerceAtLeast(0) ?: 0,
                        viewport = it.viewport,
                    )
                },
                navigationKey = Triple(content.chapter.bookId, content.chapter.index, jump),
                settings = comic,
                onPosition = { progress ->
                    viewModel.recordBodyPosition(
                        content.chapter.index,
                        progress.itemIndex,
                        progress.offsetPx,
                        progress.viewport,
                        generation = jump,
                    )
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
                OnlineComicImage(
                    page,
                    comic.copy(layout = layout, smartCrop = comic.smartCrop && preview != page.id),
                    callbacks,
                    index,
                    content.chapter.bookId,
                )
            }
        }
    }
}

@Composable
private fun OnlineComicImage(
    page: ComicPage,
    settings: ComicReaderSettings,
    callbacks: FixedPageCallbacks,
    index: Int,
    bookId: BookId,
) {
    val url = page.source
    val open = rememberSourceImageAction(url, bookId, "第 ${index + 1} 张")
    Box(Modifier.fillMaxSize()) {
        if (settings.layout.isContinuous) {
            ComicStripPageSurface(
                BookImageRequest(url, bookId = bookId, isCover = false),
                "第 ${index + 1} 张",
                settings,
                callbacks,
                Modifier.fillMaxSize(),
                open,
                part = page.part,
            )
        } else {
            ComicImageView(
                url = url,
                number = index + 1,
                bookId = bookId,
                settings = settings,
                part = page.part,
                callbacks = callbacks,
                onOpenImage = open,
            )
        }
    }
}
