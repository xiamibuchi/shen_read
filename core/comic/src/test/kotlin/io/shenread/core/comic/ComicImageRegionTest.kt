package io.shenread.core.comic

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.PageViewport
import org.junit.Test

class ComicImageRegionTest {
    @Test fun oddWidthHalvesCoverEveryPixelExactlyOnce() {
        val left = comicImageRegion(101, 50, ComicPagePart.LEFT, false) { _, _ -> -1 }
        val right = comicImageRegion(101, 50, ComicPagePart.RIGHT, false) { _, _ -> -1 }
        assertThat(left.right).isEqualTo(right.left)
        assertThat(left.width + right.width).isEqualTo(101)
    }

    @Test fun whiteOuterMarginsAreCroppedWithSafetyPadding() {
        val region = comicImageRegion(200, 200, ComicPagePart.WHOLE, true) { x, y ->
            if (x in 10 until 190 && y in 10 until 190) BLACK else WHITE
        }
        assertThat(region).isEqualTo(ComicImageRegion(8, 8, 192, 192))
    }

    @Test fun aTinyCaptionNearTheEdgeIsNeverSampledAway() {
        val region = comicImageRegion(400, 400, ComicPagePart.WHOLE, true) { x, y ->
            if ((x == 133 && y == 3) || (x in 20 until 380 && y in 20 until 380)) BLACK else WHITE
        }
        assertThat(region.top).isAtMost(3)
    }

    @Test fun blankPagesColoredBordersAndLargeMarginsRemainUncropped() {
        listOf<(Int, Int) -> Int>(
            { _, _ -> WHITE },
            { _, _ -> 0xffc8d8e8.toInt() },
            { x, y -> if (x in 60..140 && y in 60..140) BLACK else WHITE },
        ).forEach { pixel ->
            assertThat(comicImageRegion(200, 200, ComicPagePart.WHOLE, true, pixel))
                .isEqualTo(ComicImageRegion(0, 0, 200, 200))
        }
    }

    @Test fun splittingNeverTrimsTheInsideSeam() {
        val left = comicImageRegion(400, 200, ComicPagePart.LEFT, true) { x, y ->
            if (x in 10 until 190 && y in 10 until 190) BLACK else WHITE
        }
        assertThat(left.right).isEqualTo(200)
    }

    @Test fun backgroundMedianIgnoresAnIsolatedScanMark() {
        val color = comicEdgeColor(100, 100) { x, y -> if (x == 0 && y == 0) BLACK else WHITE }
        assertThat(color).isEqualTo(WHITE)
    }

    @Test fun croppedProgressRoundTripsThroughOriginalImageCoordinates() {
        val region = ComicImageRegion(12, 8, 190, 192)
        val viewport = PageViewport(.3f, .7f, 2f)
        val original = region.sourceViewport(viewport, 200, 200)
        val restored = region.croppedViewport(original, 200, 200)
        assertThat(restored.x).isWithin(.00001f).of(viewport.x)
        assertThat(restored.y).isWithin(.00001f).of(viewport.y)
        assertThat(restored.zoom).isEqualTo(2f)
    }

    private companion object {
        const val BLACK = -16777216
        const val WHITE = -1
    }
}
