package io.shenread.core.comic

import io.shenread.core.model.settings.ComicBackgroundMode
import io.shenread.core.model.settings.ComicPageMode
import io.shenread.core.model.settings.ComicSpreadMode
import io.shenread.core.model.settings.ReaderSettings

typealias ComicReadingDirection = io.shenread.core.model.settings.ComicReadingDirection
typealias ComicLayoutMode = io.shenread.core.model.settings.ComicLayoutMode
typealias ComicImageQuality = io.shenread.core.model.settings.ComicImageQuality

/** Maps a visual slot to the stable source-page index. */
fun ComicReadingDirection.sourceIndexForVisual(visualIndex: Int, pageCount: Int): Int {
    require(pageCount > 0) { "pageCount must be positive" }
    require(visualIndex in 0 until pageCount) { "visualIndex is outside the page range" }
    return if (this == ComicReadingDirection.LEFT_TO_RIGHT) visualIndex else pageCount - visualIndex - 1
}

/** Maps a stable source-page index to its visual slot. */
fun ComicReadingDirection.visualIndexForSource(sourceIndex: Int, pageCount: Int): Int {
    require(pageCount > 0) { "pageCount must be positive" }
    require(sourceIndex in 0 until pageCount) { "sourceIndex is outside the page range" }
    return if (this == ComicReadingDirection.LEFT_TO_RIGHT) sourceIndex else pageCount - sourceIndex - 1
}

/** Returns the source-page index reached by a forward or backward reading action. */
fun ComicReadingDirection.step(sourceIndex: Int, pageCount: Int, forward: Boolean): Int? {
    require(pageCount > 0) { "pageCount must be positive" }
    require(sourceIndex in 0 until pageCount) { "sourceIndex is outside the page range" }
    val delta = if (forward) 1 else -1
    return (sourceIndex + delta).takeIf { it in 0 until pageCount }
}

/** Settings consumed by the comic page host and loader. */
data class ComicReaderSettings(
    val direction: ComicReadingDirection = ComicReadingDirection.LEFT_TO_RIGHT,
    val layout: ComicLayoutMode = ComicLayoutMode.HORIZONTAL_PAGED,
    val pageSpacingDp: Int = 0,
    val preloadAhead: Int = 2,
    val preloadBehind: Int = 1,
    val maxConcurrentLoads: Int = 2,
    val animationDurationMs: Int = ReaderSettings.DEFAULT_PAGE_TURN_DURATION_MS,
    val imageQuality: ComicImageQuality = ComicImageQuality.AUTO,
    val smartCrop: Boolean = false,
    val pageMode: ComicPageMode = ComicPageMode.SINGLE,
    val coverAlone: Boolean = true,
    val spreadMode: ComicSpreadMode = ComicSpreadMode.KEEP,
    val enhance: Boolean = false,
    val backgroundMode: ComicBackgroundMode = ComicBackgroundMode.READER,
) {
    init {
        require(pageSpacingDp >= 0) { "pageSpacingDp must not be negative" }
        require(preloadAhead >= 0) { "preloadAhead must not be negative" }
        require(preloadBehind >= 0) { "preloadBehind must not be negative" }
        require(maxConcurrentLoads > 0) { "maxConcurrentLoads must be positive" }
        require(animationDurationMs >= 0) { "animationDurationMs must not be negative" }
    }
}

fun ReaderSettings.effectiveComicLayout(): ComicLayoutMode =
    if (comicLayout == ComicLayoutMode.WEBTOON) ComicLayoutMode.CONTINUOUS_PAGES else comicLayout

fun ReaderSettings.toComicReaderSettings(): ComicReaderSettings = ComicReaderSettings(
    direction = comicDirection,
    layout = effectiveComicLayout(),
    pageSpacingDp = if (comicLayout == ComicLayoutMode.WEBTOON) 0 else comicPageSpacingDp,
    preloadAhead = comicPreloadPages,
    animationDurationMs = pageTurnDurationMs,
    pageMode = comicPageMode,
    coverAlone = comicCoverAlone,
    spreadMode = comicSpreadMode,
    smartCrop = comicCropBorders,
    enhance = comicEnhance,
    backgroundMode = comicBackgroundMode,
)
