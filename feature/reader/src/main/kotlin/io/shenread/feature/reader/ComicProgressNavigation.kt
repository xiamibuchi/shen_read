package io.shenread.feature.reader

import io.shenread.core.comic.*
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicSpreadMode
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.isContinuous
import kotlinx.coroutines.CancellationException

internal fun imageReadingLocator(
    content: ChapterContent,
    index: Int = 0,
    scroll: Int = 0,
    viewport: PageViewport? = null,
) = ReadingLocator(
    "images-v1", index.toLong(), content.chapter.index, resource = "images", offsetInChapter = scroll.toLong(),
    viewport = viewport, chapterTitle = content.chapter.title, chapterUrl = content.chapter.url,
    sourceKey = content.sourceKey,
)

internal fun pageReadingFraction(page: LocalPage, viewport: PageViewport, settings: ReaderSettings): Double =
    if (page.format == LocalPageFormat.IMAGE) {
        ComicProgress(0, page.index, viewport = viewport).sourceFraction(page.count, settings.comicDirection)
    } else {
        (page.index + 1).toDouble() / page.count
    }

internal fun comicReadingFraction(
    content: ChapterContent?,
    chapters: List<BookChapter>,
    index: Int,
    viewport: PageViewport?,
    settings: ReaderSettings,
): Double? {
    val images = content?.body as? ChapterBody.Images ?: return null
    if (images.urls.isEmpty()) return null
    val readable = chapters.filterNot { it.isVolume }
    val slot = readable.indexOfFirst { it.index == content.chapter.index }
    if (slot < 0) return null
    val fraction = ComicProgress(content.chapter.index, index, viewport = viewport)
        .sourceFraction(images.urls.size, settings.comicDirection)
    return (slot + fraction) / readable.size
}

@Suppress("TooGenericExceptionCaught") // Image-load errors belong to the UI; cancellation must still propagate.
internal suspend fun resolveFractionPosition(
    content: ChapterContent?,
    chapters: List<BookChapter>,
    settings: ReaderSettings,
    fraction: Double,
    load: suspend (Int) -> ChapterContent,
    fallback: suspend () -> ReadingLocator?,
    failure: (Exception) -> Unit,
): ReadingLocator? = try {
    if (content?.body is ChapterBody.Images) {
        comicFractionLocator(
            content,
            chapters,
            settings,
            fraction,
            load,
        )
    } else {
        fallback()
    }
} catch (error: Exception) {
    if (error is CancellationException) throw error
    failure(error)
    null
}

/** Resolve percentages against image pages, never against the text-import index. */
internal suspend fun comicFractionLocator(
    content: ChapterContent,
    chapters: List<BookChapter>,
    settings: ReaderSettings,
    fraction: Double,
    load: suspend (Int) -> ChapterContent,
): ReadingLocator? {
    val page = content.body.fixedPage()
    val layout = settings.toComicReaderSettings()
    val split = layout.pageMode == ComicPageMode.SINGLE && layout.spreadMode == ComicSpreadMode.SPLIT &&
        (layout.layout.isContinuous || layout.pageMode == ComicPageMode.SINGLE)
    if (page != null) {
        val target = comicFractionPosition(0, page.count, fraction, layout.direction, split)
        val loaded = load(target.itemIndex).body.fixedPage() ?: return null
        check(loaded.revision == page.revision && loaded.count == page.count) { "漫画已变化，请重新打开" }
        return ReadingLocator(
            loaded.revision,
            loaded.index.toLong(),
            loaded.index,
            resource = loaded.format.resource,
            pageId = loaded.id,
            viewport = target.viewport,
        )
    }
    val readable = chapters.filterNot { it.isVolume }
    if (readable.isEmpty()) return null
    val scaled = fraction.coerceIn(0.0, 1.0) * readable.size
    val slot = comicFractionPosition(0, readable.size, fraction, layout.direction, false).itemIndex
    val loaded = load(readable[slot].index)
    val body = loaded.body as? ChapterBody.Images ?: return null
    if (body.urls.isEmpty()) return null
    val target = comicFractionPosition(loaded.chapter.index, body.urls.size, scaled - slot, layout.direction, split)
    return imageReadingLocator(loaded, target.itemIndex, viewport = target.viewport)
}
