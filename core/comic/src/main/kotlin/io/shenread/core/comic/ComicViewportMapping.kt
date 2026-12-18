package io.shenread.core.comic

import io.shenread.core.model.book.PageViewport

/** Continuous hosts use displayed-image coordinates; stored locators always use the source image. */
data class ComicViewportMapping(val region: ComicImageRegion, val sourceWidth: Int, val sourceHeight: Int) {
    fun toSource(viewport: PageViewport): PageViewport = region.sourceViewport(viewport, sourceWidth, sourceHeight)
    fun toSurface(viewport: PageViewport): PageViewport = region.croppedViewport(viewport, sourceWidth, sourceHeight)
}
