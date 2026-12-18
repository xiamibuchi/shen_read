package io.shenread.feature.reader.page

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.settings.ReaderPageTurnEffect
import org.junit.Assert.*
import org.junit.Test

class ReaderPageMotionTest {
    @Test fun bookEndsDoNotConsumeAdmissionAndImmediateReverseStillWorks() {
        val view = reader(ReaderPageTurnEffect.NONE)
        var chapterRequests = 0
        onMain {
            view.hasPreviousChapter = false
            view.hasNextChapter = false
            view.onRequestPreviousChapter = { chapterRequests++ }
            view.onRequestNextChapter = { chapterRequests++ }
            repeat(10) { view.turnPrevious() }
            assertEquals(0, view.currentPage)
            view.turnNext()
            assertEquals(1, view.currentPage)
        }
        SystemClock.sleep(210)
        onMain {
            view.seekToPage(view.pageCount - 1)
            repeat(10) { view.turnNext() }
            assertEquals(view.pageCount - 1, view.currentPage)
            view.turnPrevious()
            assertEquals(view.pageCount - 2, view.currentPage)
            assertEquals(0, chapterRequests)
        }
    }

    @Test fun reversingDuringPresentationCannotCrossAChapterBoundary() {
        val view = reader(ReaderPageTurnEffect.COVER)
        onMain {
            var chapterRequests = 0
            view.onRequestNextChapter = { chapterRequests++ }
            view.onRequestPreviousChapter = { chapterRequests++ }
            view.seekToPage(view.pageCount - 1)
            view.turnPrevious()
            assertTrue(view.isTurning)
            repeat(10) { view.turnNext() }
            assertEquals(0, chapterRequests)
            view.cancelPageTurn()
            assertEquals(view.pageCount - 1, view.currentPage)
            view.seekToPage(0)
            view.turnNext()
            assertTrue(view.isTurning)
            repeat(10) { view.turnPrevious() }
            assertEquals(0, chapterRequests)
            view.cancelPageTurn()
            assertEquals(0, view.currentPage)
        }
    }

    @Test fun contentPaddingKeepsFullPaperSnapshotsAndOnlyRealMarginChangesInvalidateThem() {
        val view = reader(ReaderPageTurnEffect.COVER)
        onMain { view.setContentPadding(20, 30, 20, 70) }
        awaitLayout(view)
        onMain {
            fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
                .apply { isAccessible = true }.get(owner)
            (field(view, "warmPages") as Runnable).run()
            val turn = requireNotNull(field(view, "turn"))
            val pages = (field(turn, "prepared") as Map<*, *>).toMap()
            val layout = field(view, "layout") as android.text.StaticLayout
            assertEquals(view.width - 40, layout.width)
            assertTrue(pages.isNotEmpty())
            pages.values.forEach { value ->
                val bitmap = value as android.graphics.Bitmap
                assertEquals(view.width, bitmap.width)
                assertEquals(view.height, bitmap.height)
            }
            view.setContentPadding(20, 30, 20, 70)
            assertSame(layout, field(view, "layout"))
            assertEquals(pages, field(turn, "prepared"))
            view.setContentPadding(25, 30, 25, 70)
            assertTrue(pages.values.all { (it as android.graphics.Bitmap).isRecycled })
        }
        awaitLayout(view)
    }

    @Test fun gestureSettingsKeepLayoutAndPixelsAndDiscardTheCancelledPointerStream() {
        val view = reader(ReaderPageTurnEffect.COVER)
        val swipeStart = view.width * .75f
        onMain {
            fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
                .apply { isAccessible = true }.get(owner)
            view.seekToPage(2)
            (field(view, "warmPages") as Runnable).run()
            val turn = requireNotNull(field(view, "turn"))
            val pixels = (field(turn, "prepared") as Map<*, *>).toMap()
            assertTrue(pixels.isNotEmpty())
            val layout = field(view, "layout")
            val anchor = view.currentReadingOffset()
            for (effect in ReaderPageTurnEffect.entries.filterNot { it == ReaderPageTurnEffect.SCROLL }) {
                view.style = view.style.copy(pageTurnEffect = effect, nextZoneFraction = .8f, swipeThresholdPx = 70f)
                assertSame(layout, field(view, "layout"))
                assertEquals(pixels, field(turn, "prepared"))
                assertEquals(anchor, view.currentReadingOffset())
                assertFalse(view.isPaginating)
            }
            view.style = view.style.copy(pageTurnEffect = ReaderPageTurnEffect.COVER)
            val down = SystemClock.uptimeMillis()
            fun input(action: Int, x: Float) {
                MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, 400f, 0).also {
                    view.onTouchEvent(it)
                    it.recycle()
                }
            }
            input(MotionEvent.ACTION_DOWN, swipeStart)
            input(MotionEvent.ACTION_MOVE, 240f)
            assertTrue(view.isTurning)
            view.style = view.style.copy(pageTurnEffect = ReaderPageTurnEffect.FADE)
            assertFalse(view.isTurning)
            input(MotionEvent.ACTION_UP, 180f)
            assertEquals(anchor, view.currentReadingOffset())
            assertEquals(pixels, field(turn, "prepared"))
            view.style = view.style.copy(pageTurnEffect = ReaderPageTurnEffect.NONE)
            gesture(view, listOf(swipeStart to 400f, 240f to 400f, 180f to 400f))
            assertEquals(3, view.currentPage)
            assertSame(layout, field(view, "layout"))
            view.style = view.style.copy(backgroundColorArgb = Color.GREEN)
            assertTrue((field(turn, "prepared") as Map<*, *>).isEmpty())
            assertTrue(pixels.values.all { (it as android.graphics.Bitmap).isRecycled })
        }
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun awaitLayout(view: PaginatedTextView) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = !view.isPaginating && view.pageCount > 0 }
            if (ready) return
            Thread.sleep(10)
        }
        fail("未完成分页")
    }

    private fun reader(effect: ReaderPageTurnEffect): PaginatedTextView {
        lateinit var view: PaginatedTextView
        onMain {
            view = PaginatedTextView(ApplicationProvider.getApplicationContext<Context>())
            view.style = view.style.copy(pageTurnEffect = effect)
            view.text = "一段原始正文，保留字符与位置😀。\n".repeat(1000)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 600, 900)
        }
        awaitLayout(view)
        return view
    }

    private fun gesture(view: PaginatedTextView, points: List<Pair<Float, Float>>, cancel: Boolean = false) {
        val down = SystemClock.uptimeMillis()
        points.forEachIndexed { i, (x, y) ->
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                points.lastIndex -> if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(down, down + i * 40L, action, x, y, 0)
            view.onTouchEvent(event)
            event.recycle()
        }
    }

    @Test fun dragBackInNoAnimationModeAndSystemCancelNeverBecomeAnEdgeTap() {
        val view = reader(ReaderPageTurnEffect.NONE)
        val swipeStart = view.width * .75f
        onMain {
            view.seekToPage(2)
            val anchor = view.currentReadingOffset()
            var changes = 0
            view.onPageChanged = { _, _ -> changes++ }
            gesture(view, listOf(swipeStart to 400f, 240f to 400f, swipeStart - 5f to 400f))
            assertEquals(2, view.currentPage)
            assertEquals(anchor, view.currentReadingOffset())
            assertEquals(0, changes)
            gesture(view, listOf(swipeStart to 400f, 240f to 400f, 240f to 400f), cancel = true)
            assertEquals(anchor, view.currentReadingOffset())
            assertEquals(0, changes)
            val down = SystemClock.uptimeMillis()
            listOf(MotionEvent.ACTION_DOWN to swipeStart, MotionEvent.ACTION_MOVE to 240f).forEach { (action, x) ->
                val event = MotionEvent.obtain(down, down + 40, action, x, 400f, 0)
                view.onTouchEvent(event)
                event.recycle()
            }
            view.cancelPageTurn()
            MotionEvent.obtain(down, down + 80, MotionEvent.ACTION_UP, 180f, 400f, 0).also {
                view.onTouchEvent(it)
                it.recycle()
            }
            assertEquals(anchor, view.currentReadingOffset())
            assertEquals(0, changes)
            gesture(view, listOf(swipeStart to 400f, 240f to 400f, 180f to 400f))
            assertEquals(3, view.currentPage)
            assertEquals(1, changes)
            assertTrue(view.currentReadingOffset() > anchor)
        }
    }

    @Test fun edgeBackGestureIsRejectedBeforeTurnIntervalOrSnapshotPreparation() {
        val view = reader(ReaderPageTurnEffect.COVER)
        onMain {
            fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
                .apply { isAccessible = true }.get(owner)
            val limiter = field(view, "turnLimiter") as ReaderTurnLimiter
            val guard = requireNotNull(field(view, "backGestureGuard"))
            val turn = requireNotNull(field(view, "turn"))
            val fallback = 24 * view.resources.displayMetrics.density
            val down = SystemClock.uptimeMillis()
            fun input(action: Int, x: Float) {
                MotionEvent.obtain(down, down, action, x, 400f, 0).also {
                    view.onTouchEvent(it)
                    it.recycle()
                }
            }
            // Reproduce the old fixture's starting point and record the actual device geometry.
            input(MotionEvent.ACTION_DOWN, 540f)
            android.util.Log.i(
                "ReaderGestureAdmission",
                "width=${view.width} density=${view.resources.displayMetrics.density}" +
                    " fallback=$fallback oldStart=540 reserved=${field(guard, "reserved")}" +
                    " limiterAllowed=${limiter.canStart()} lastStart=${field(limiter, "lastStart")}",
            )
            input(MotionEvent.ACTION_CANCEL, 540f)

            input(MotionEvent.ACTION_DOWN, view.width - fallback / 2)
            input(MotionEvent.ACTION_MOVE, view.width / 2f)
            assertEquals(true, field(guard, "reserved"))
            assertTrue(limiter.canStart())
            assertNull(field(limiter, "lastStart"))
            assertFalse(view.isTurning)
            assertEquals(false, field(view, "pageTurnFailed"))
            assertTrue((field(turn, "prepared") as Map<*, *>).isEmpty())
            input(MotionEvent.ACTION_CANCEL, view.width / 2f)

            // An immediate retry from inside the page must start, then cancellation refunds it.
            input(MotionEvent.ACTION_DOWN, view.width * .75f)
            input(MotionEvent.ACTION_MOVE, view.width * .4f)
            assertTrue(view.isTurning)
            assertFalse(limiter.canStart())
            view.cancelPageTurn()
            assertTrue(limiter.canStart())
            assertNull(field(limiter, "lastStart"))
        }
    }

    @Test fun clearingSelectionOnlyDiscardsSnapshotsWhenVisibleSelectionChanges() {
        val view = reader(ReaderPageTurnEffect.COVER)
        onMain {
            fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
                .apply { isAccessible = true }.get(owner)
            val turn = field(view, "turn") as TextPageTurn
            (field(view, "warmPages") as Runnable).run()
            val prepared = (field(turn, "prepared") as Map<*, *>).toMap()
            assertTrue(prepared.isNotEmpty())
            view.clearSelection()
            assertEquals(prepared, field(turn, "prepared"))
            view.applySelection(0, 3)
            assertTrue((field(turn, "prepared") as Map<*, *>).isEmpty())
            assertTrue(prepared.values.all { (it as android.graphics.Bitmap).isRecycled })
            turn.warm(listOf(0), view.width, view.height) { canvas, _ -> view.draw(canvas) }
            val selected = (field(turn, "prepared") as Map<*, *>).toMap()
            assertTrue(selected.isNotEmpty())
            view.clearSelection()
            assertNull(view.selection)
            assertTrue((field(turn, "prepared") as Map<*, *>).isEmpty())
            assertTrue(selected.values.all { (it as android.graphics.Bitmap).isRecycled })
        }
    }

    @Test fun continuousReadingMovesWithinPageAndPreservesAnchorAcrossModeReflowAndBackground() {
        val view = reader(ReaderPageTurnEffect.SCROLL)
        var anchor = 0
        onMain {
            gesture(view, listOf(300f to 700f, 300f to 520f, 300f to 520f), cancel = true)
            assertTrue(view.continuousScrollOffset > 0f)
            assertTrue(view.continuousScrollOffset < 220f)
            assertEquals(0, view.currentPage)
            anchor = view.currentReadingOffset()
            assertTrue(anchor > 0)
            assertEquals(anchor, view.currentPageStartOffset())
            val pixels = view.continuousScrollOffset
            view.style = view.style.copy(backgroundColorArgb = Color.GREEN)
            assertEquals(pixels, view.continuousScrollOffset, 0f)
            view.style = view.style.copy(pageTurnEffect = ReaderPageTurnEffect.NONE)
            assertEquals(anchor, view.currentReadingOffset())
            view.style = view.style.copy(textSizeSp = 26f, pageTurnEffect = ReaderPageTurnEffect.SCROLL)
        }
        awaitLayout(view)
        onMain {
            assertEquals(anchor, view.currentReadingOffset())
            assertEquals(view.pageOfOffset(anchor), view.currentPage)
            assertTrue(view.continuousScrollOffset > 0f)
        }
    }

    @Test fun reachingChapterBottomDoesNotSkipUnreadLastViewportButAnotherEdgeGestureContinues() {
        val view = reader(ReaderPageTurnEffect.SCROLL)
        onMain {
            var next = 0
            view.onRequestNextChapter = { next++ }
            view.seekToPage(view.pageCount - 2)
            gesture(view, listOf(300f to 800f, 300f to -4000f, 300f to -4000f))
            assertEquals("第一次到达章底应保留末屏", 0, next)
            gesture(view, listOf(300f to 700f, 300f to 100f, 300f to 100f))
            assertEquals(1, next)
        }
    }
}
