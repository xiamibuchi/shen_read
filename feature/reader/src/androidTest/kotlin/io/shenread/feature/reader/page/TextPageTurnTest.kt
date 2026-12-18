package io.shenread.feature.reader.page

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Test

class TextPageTurnTest {
    @Test fun failedSecondSnapshotRollsBackAndAllowsExplicitRetryWithoutCommitting() = onMain {
        val commits = mutableListOf<Int>()
        var failures = 0
        val turn = TextPageTurn({}, { commits.add(it) }).apply { onFailure = { failures++ } }
        turn.prepare(0, 2, 1, ReaderPageTurnEffect.COVER, 200, 100) { canvas, page ->
            if (page > 0) throw OutOfMemoryError("受控快照失败")
            capture(canvas, page)
        }
        assertEquals(1, failures)
        assertNull(turn.target)
        assertTrue(commits.isEmpty())
        Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).let {
            assertFalse(turn.draw(Canvas(it), 200, 100))
            it.recycle()
        }
        turn.settle(true, 250, animated = false)
        assertTrue(commits.isEmpty())
        turn.prepare(0, 2, 1, ReaderPageTurnEffect.COVER, 200, 100, ::capture)
        turn.settle(true, 250, animated = false)
        assertEquals(listOf(2), commits)
        assertEquals(1, failures)
    }

    @Test fun warmedPagesNeedNoRasterWorkDuringDragOrRegrab() = onMain {
        val turn = TextPageTurn({}, {})
        val captured = mutableListOf<Int>()
        turn.warm(listOf(0, 1, 2), 200, 100) { canvas, page ->
            captured += page
            capture(canvas, page)
        }
        assertNull(turn.target)
        turn.prepare(0, 1, 1, ReaderPageTurnEffect.COVER, 200, 100) { _, _ ->
            error("Drag must reuse the warmed page")
        }
        turn.drag(100f, 200)
        val held = turn.progress
        assertTrue(turn.grab())
        turn.drag(-20f, 200)
        assertTrue(turn.progress < held)
        turn.settle(false, 300, animated = false)
        assertEquals(listOf(0, 1, 2), captured)
        turn.warm(listOf(1, 2, 3), 200, 100) { canvas, page ->
            captured += page
            capture(canvas, page)
        }
        assertEquals(listOf(0, 1, 2, 3), captured)
        turn.clearPrepared()
    }

    @Test fun intervalLimitsNewPagesWithoutThrottlingDragOrCancelledRetry() = onMain {
        var now = 0L
        val commits = mutableListOf<Int>()
        val turn = TextPageTurn({}, { commits += it }, ReaderTurnLimiter { now })
        turn.prepare(0, 1, 1, ReaderPageTurnEffect.COVER, 200, 100, ::capture)
        turn.drag(100f, 200)
        val held = turn.progress
        assertTrue(turn.grab())
        turn.drag(-20f, 200)
        assertTrue(turn.progress < held)
        turn.settle(false, 250, animated = false)
        turn.prepare(0, 1, 1, ReaderPageTurnEffect.COVER, 200, 100, ::capture)
        assertNotNull(turn.target)
        turn.settle(true, 250, animated = false)
        now = 199
        turn.prepare(1, 2, 1, ReaderPageTurnEffect.COVER, 200, 100, ::capture)
        assertNull(turn.target)
        assertEquals(listOf(1), commits)
        now = 200
        turn.prepare(1, 2, 1, ReaderPageTurnEffect.COVER, 200, 100, ::capture)
        assertNotNull(turn.target)
        turn.settle(true, 250, animated = false)
        assertEquals(listOf(1, 2), commits)
        turn.clearPrepared()
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun capture(canvas: Canvas, page: Int) {
        canvas.drawColor(if (page == 0) Color.RED else Color.BLUE)
        val paint = Paint().apply { color = if (page == 0) Color.GREEN else Color.YELLOW }
        canvas.drawRect(0f, 0f, 30f, 100f, paint)
    }

    private fun render(turn: TextPageTurn): Bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).also {
        assertTrue(turn.draw(Canvas(it), 200, 100))
    }

    @Test fun allPagedEffectsCommitOnlyOnCompletedSettleAndCancelledPreviewNeverCommits() = onMain {
        ReaderPageTurnEffect.entries.filter { it != ReaderPageTurnEffect.SCROLL }.forEach { effect ->
            val commits = mutableListOf<Int>()
            val turn = TextPageTurn({}, { commits.add(it) })
            turn.prepare(0, 2, 1, effect, 200, 100, ::capture)
            turn.drag(110f, 200)
            assertTrue(commits.isEmpty())
            turn.settle(false, 250, animated = false)
            assertNull(turn.target)
            assertTrue(commits.isEmpty())
            turn.prepare(0, 2, 1, effect, 200, 100, ::capture)
            turn.settle(true, 250, animated = false)
            assertEquals(listOf(2), commits)
            assertNull(turn.target)
            turn.cancel()
            assertEquals(listOf(2), commits)
        }
    }

    @Test fun coverIntroducesNextPageAboveStationaryCurrentPageAndFadeReallyBlends() = onMain {
        val cover = TextPageTurn({}, {})
        cover.prepare(0, 1, 1, ReaderPageTurnEffect.COVER, 200, 100, ::capture)
        cover.drag(100f, 200)
        render(cover).let {
            assertEquals(Color.GREEN, it.getPixel(10, 50))
            assertEquals(Color.YELLOW, it.getPixel(110, 50))
            assertEquals(Color.BLUE, it.getPixel(170, 50))
            it.recycle()
        }
        cover.cancel()
        val fade = TextPageTurn({}, {})
        fade.prepare(0, 1, 1, ReaderPageTurnEffect.FADE, 200, 100, ::capture)
        fade.drag(100f, 200)
        render(fade).let {
            val pixel = it.getPixel(170, 50)
            assertTrue(Color.red(pixel) in 120..135)
            assertTrue(Color.blue(pixel) in 120..135)
            assertEquals(0, Color.green(pixel))
            it.recycle()
        }
        fade.cancel()
    }
}
