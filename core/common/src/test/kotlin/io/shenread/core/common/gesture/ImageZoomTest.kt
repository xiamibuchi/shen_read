package io.shenread.core.common.gesture

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ImageZoomTest {
    @Test
    fun startsUnzoomedWithoutOffset() {
        val zoom = ImageZoom()

        assertThat(zoom.scale).isEqualTo(1f)
        assertThat(zoom.offsetX).isEqualTo(0f)
        assertThat(zoom.offsetY).isEqualTo(0f)
        assertThat(zoom.isZoomed).isFalse()
    }

    @Test
    fun zoomIsBoundedByTheAllowedRange() {
        val wide = ImageZoom(scale = 3f).transformed(4f, 0f, 0f, 1000f, 1000f)
        val narrow = ImageZoom(scale = 3f).transformed(0.01f, 0f, 0f, 1000f, 1000f)

        assertThat(wide.scale).isEqualTo(ImageZoom.MAX_SCALE)
        assertThat(narrow.scale).isEqualTo(ImageZoom.MIN_SCALE)
    }

    @Test
    fun panIsClampedToTheZoomedOverhang() {
        val zoomed = ImageZoom(scale = 3f).transformed(1f, 10_000f, -10_000f, 1000f, 600f)

        assertThat(zoomed.offsetX).isEqualTo(1000f)
        assertThat(zoomed.offsetY).isEqualTo(-600f)
    }

    @Test
    fun panStaysCenteredWhenNotZoomed() {
        val zoom = ImageZoom().transformed(1f, 320f, -180f, 1000f, 600f)

        assertThat(zoom.scale).isEqualTo(1f)
        assertThat(zoom.offsetX).isEqualTo(0f)
        assertThat(zoom.offsetY).isEqualTo(0f)
    }

    @Test
    fun shrinkingBackToOneDropsTheOffset() {
        val zoom = ImageZoom(scale = 4f, offsetX = 600f, offsetY = -300f)
            .transformed(0.1f, 0f, 0f, 1000f, 600f)

        assertThat(zoom.scale).isEqualTo(ImageZoom.MIN_SCALE)
        assertThat(zoom.offsetX).isEqualTo(0f)
        assertThat(zoom.offsetY).isEqualTo(0f)
    }

    @Test
    fun unmeasuredViewportCannotPan() {
        val zoom = ImageZoom().transformed(2f, 200f, 200f, 0f, 0f)

        assertThat(zoom.scale).isEqualTo(2f)
        assertThat(zoom.offsetX).isEqualTo(0f)
        assertThat(zoom.offsetY).isEqualTo(0f)
    }

    @Test
    fun smallerViewportReclampsTheExistingOffset() {
        val zoom = ImageZoom(scale = 3f, offsetX = 1500f, offsetY = -500f).clampedTo(1000f, 400f)

        assertThat(zoom.offsetX).isEqualTo(1000f)
        assertThat(zoom.offsetY).isEqualTo(-400f)
    }

    @Test
    fun offsetsInsideTheLimitStayUntouched() {
        val zoom = ImageZoom(scale = 3f, offsetX = 900f, offsetY = 0f).clampedTo(1000f, 400f)

        assertThat(zoom.offsetX).isEqualTo(900f)
        assertThat(zoom.offsetY).isEqualTo(0f)
    }

    @Test
    fun panLimitIgnoresUnusableViewports() {
        assertThat(ImageZoom.panLimit(0f, 2f)).isEqualTo(0f)
        assertThat(ImageZoom.panLimit(Float.NaN, 2f)).isEqualTo(0f)
        assertThat(ImageZoom.panLimit(Float.POSITIVE_INFINITY, 2f)).isEqualTo(0f)
        assertThat(ImageZoom.panLimit(800f, 1f)).isEqualTo(0f)
        assertThat(ImageZoom.panLimit(800f, 2f)).isEqualTo(400f)
    }
}
