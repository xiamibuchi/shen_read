package io.shenread.core.model.settings

enum class ComicReadingAxis { HORIZONTAL, VERTICAL }

enum class ComicTurnMode { PAGED, CONTINUOUS }

val ComicLayoutMode.axis: ComicReadingAxis
    get() = when (this) {
        ComicLayoutMode.HORIZONTAL_PAGED, ComicLayoutMode.HORIZONTAL_CONTINUOUS -> ComicReadingAxis.HORIZONTAL
        else -> ComicReadingAxis.VERTICAL
    }

val ComicLayoutMode.turnMode: ComicTurnMode
    get() = when (this) {
        ComicLayoutMode.HORIZONTAL_PAGED, ComicLayoutMode.VERTICAL_PAGED -> ComicTurnMode.PAGED
        else -> ComicTurnMode.CONTINUOUS
    }

val ComicLayoutMode.isContinuous: Boolean get() = turnMode == ComicTurnMode.CONTINUOUS

fun comicLayout(axis: ComicReadingAxis, mode: ComicTurnMode): ComicLayoutMode = when {
    axis == ComicReadingAxis.HORIZONTAL && mode == ComicTurnMode.PAGED -> ComicLayoutMode.HORIZONTAL_PAGED
    axis == ComicReadingAxis.HORIZONTAL -> ComicLayoutMode.HORIZONTAL_CONTINUOUS
    mode == ComicTurnMode.PAGED -> ComicLayoutMode.VERTICAL_PAGED
    else -> ComicLayoutMode.CONTINUOUS_PAGES
}

fun ReaderSettings.withComicAxis(axis: ComicReadingAxis): ReaderSettings =
    copy(comicLayout = comicLayout(axis, comicLayout.turnMode))

fun ReaderSettings.withComicTurnMode(mode: ComicTurnMode): ReaderSettings =
    copy(comicLayout = comicLayout(comicLayout.axis, mode))
