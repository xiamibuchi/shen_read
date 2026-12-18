package io.shenread.core.epub

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class EpubPageTurnHostTest {
    @Test fun captureUsesTheLatestNativePageAndKeepsUnfinishedTurnsAtTheirOrigin() = runBlocking {
        withContext(Dispatchers.Main) {
            val original = EpubLocation("first.xhtml", progression = .5)
            val previous = EpubLocation("first.xhtml", progression = .25)
            val plain = host(ReaderPageTurnEffect.NONE)
            try {
                plain.onLocation(original)
                assertEquals(previous, plain.captureReadingLocation(previous))
            } finally {
                plain.dispose()
            }
            val animated = host(ReaderPageTurnEffect.COVER)
            try {
                animated.getChildAt(0).layout(0, 0, 320, 480)
                animated.onLocation(original)
                animated.nativeTurn = { true }
                assertTrue(animated.turn(false))
                animated.onLocation(previous)
                assertEquals(original, animated.captureReadingLocation(previous))
            } finally {
                animated.dispose()
            }
        }
    }

    @Test fun bothSystemBackEdgesReserveTheWholeTouchSequenceAndCancelDoesNotBlockTheNextGesture() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.NONE)
            var nativeTurns = 0
            var childTouches = 0
            host.nativeTurn = {
                nativeTurns++
                true
            }
            host.getChildAt(0).setOnTouchListener { _, _ ->
                childTouches++
                true
            }
            val time = SystemClock.uptimeMillis()
            fun input(action: Int, x: Float) {
                MotionEvent.obtain(time, time + 30, action, x, 200f, 0).also {
                    host.dispatchTouchEvent(it)
                    it.recycle()
                }
            }
            for (edge in listOf(1f, 319f)) {
                input(MotionEvent.ACTION_DOWN, edge)
                input(MotionEvent.ACTION_MOVE, 160f)
                input(MotionEvent.ACTION_UP, 100f)
            }
            assertEquals(0, nativeTurns)
            assertEquals(0, childTouches)
            input(MotionEvent.ACTION_DOWN, 1f)
            input(MotionEvent.ACTION_CANCEL, 160f)
            input(MotionEvent.ACTION_DOWN, 160f)
            assertTrue("中央触摸仍交给正文", childTouches > 0)
            input(MotionEvent.ACTION_CANCEL, 160f)
            host.dispose()
        }
    }

    @Test fun coverAndFadeAnimateTheLiveTargetAndCaptureOnlyTheSource() = runBlocking {
        withContext(Dispatchers.Main) {
            for (effect in listOf(ReaderPageTurnEffect.COVER, ReaderPageTurnEffect.FADE, ReaderPageTurnEffect.SLIDE)) {
                val host = host(effect)
                val child = host.getChildAt(0)
                child.layout(0, 0, 320, 480)
                val original = EpubLocation("first.xhtml", progression = .1)
                val next = EpubLocation("second.xhtml", progression = 0.0)
                val events = mutableListOf<io.shenread.core.common.performance.ReaderPerformanceTrace.Event>()
                io.shenread.core.common.performance.ReaderPerformanceTrace.sink = events::add
                try {
                    child.setBackgroundColor(android.graphics.Color.RED)
                    host.onLocation(original)
                    host.nativeTurn = {
                        child.setBackgroundColor(android.graphics.Color.BLUE)
                        true
                    }
                    assertTrue(host.turn(true))
                    host.onLocation(next)
                    val progress = host.javaClass.getDeclaredField("progress").apply { isAccessible = true }
                    progress.setFloat(host, .5f)
                    val frame = android.graphics.Bitmap.createBitmap(320, 480, android.graphics.Bitmap.Config.ARGB_8888)
                    host.draw(android.graphics.Canvas(frame))
                    if (effect == ReaderPageTurnEffect.FADE) {
                        assertTrue(android.graphics.Color.red(frame.getPixel(160, 240)) > 80)
                        assertTrue(android.graphics.Color.blue(frame.getPixel(160, 240)) > 80)
                    } else {
                        assertEquals("$effect 旧页", android.graphics.Color.RED, frame.getPixel(40, 240))
                        assertEquals("$effect 实时目标页", android.graphics.Color.BLUE, frame.getPixel(280, 240))
                    }
                    // Mutating the real target must affect the next animation frame without another capture.
                    child.setBackgroundColor(android.graphics.Color.GREEN)
                    host.draw(android.graphics.Canvas(frame))
                    assertTrue(android.graphics.Color.green(frame.getPixel(280, 240)) > 80)
                    assertEquals(1, events.count { it.name == "epub.snapshot" })
                    frame.recycle()
                } finally {
                    io.shenread.core.common.performance.ReaderPerformanceTrace.sink = null
                    host.dispose()
                }
            }
        }
    }

    @Test fun rejectedBookEndRequestsReleaseAdmissionForImmediateReverse() = runBlocking {
        withContext(Dispatchers.Main) {
            for (effect in listOf(ReaderPageTurnEffect.NONE, ReaderPageTurnEffect.COVER)) {
                for (atEnd in listOf(false, true)) {
                    val host = host(effect, ReaderTurnLimiter { 0L })
                    val original = EpubLocation("edge.xhtml", progression = if (atEnd) 1.0 else 0.0)
                    host.onLocation(original)
                    host.nativeTurn = { it != atEnd }
                    repeat(10) {
                        assertFalse(host.turn(atEnd))
                        assertFalse(host.isTurning)
                    }
                    assertTrue(host.turn(!atEnd))
                    host.dispose()
                }
            }
        }
    }

    @Test fun contentGuttersStayInsideFullPaperSnapshots() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            host.setContentInsets(20, 40, 24)
            host.getChildAt(0).setBackgroundColor(android.graphics.Color.RED)
            host.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            )
            host.layout(0, 0, 320, 480)
            val snapshot = host.javaClass.getDeclaredMethod("snapshotViewport").apply { isAccessible = true }
                .invoke(host) as android.graphics.Bitmap
            assertEquals(320, snapshot.width)
            assertEquals(480, snapshot.height)
            assertEquals(android.graphics.Color.RED, snapshot.getPixel(25, 30))
            assertNotEquals(android.graphics.Color.RED, snapshot.getPixel(25, 10))
            assertNotEquals(android.graphics.Color.RED, snapshot.getPixel(10, 20))
            assertNotEquals(android.graphics.Color.RED, snapshot.getPixel(310, 20))
            assertNotEquals(android.graphics.Color.RED, snapshot.getPixel(25, 470))
            snapshot.recycle()
            host.dispose()
        }
    }

    @Test fun coldPaperAndSnapshotsIncludeTheSameBackgroundOutsideTextSafeAreas() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.SLIDE)
            val top = android.graphics.Color.BLUE
            val bottom = android.graphics.Color.GREEN
            host.pageBackground = object : androidx.compose.ui.graphics.painter.Painter() {
                override val intrinsicSize = androidx.compose.ui.geometry.Size.Unspecified
                override fun androidx.compose.ui.graphics.drawscope.DrawScope.onDraw() {
                    drawRect(androidx.compose.ui.graphics.Color(top))
                    drawRect(
                        androidx.compose.ui.graphics.Color(bottom),
                        topLeft = androidx.compose.ui.geometry.Offset(0f, size.height / 2),
                        size = androidx.compose.ui.geometry.Size(size.width, size.height / 2),
                    )
                }
            }
            host.setPaperInsets(10, 40, 20, 60)
            host.getChildAt(0).setBackgroundColor(android.graphics.Color.RED)
            host.measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            )
            host.layout(0, 0, 320, 480)
            val cold = android.graphics.Bitmap.createBitmap(320, 480, android.graphics.Bitmap.Config.ARGB_8888)
            host.draw(android.graphics.Canvas(cold))
            assertEquals(top, cold.getPixel(0, 0))
            assertEquals(bottom, cold.getPixel(319, 479))
            assertEquals("原文档调整边距后仍应可见，无需等待新文档加载", android.graphics.Color.RED, cold.getPixel(100, 100))
            assertTrue(host.layoutReady)
            val snapshot = host.javaClass.getDeclaredMethod("snapshotViewport").apply { isAccessible = true }
                .invoke(host) as android.graphics.Bitmap
            assertEquals(top, snapshot.getPixel(0, 0))
            assertEquals(bottom, snapshot.getPixel(319, 479))
            assertEquals(android.graphics.Color.RED, snapshot.getPixel(100, 100))
            assertEquals(0, host.left)
            assertEquals(480, host.height)
            cold.recycle()
            snapshot.recycle()
            host.dispose()
        }
    }

    @Test fun replacingThePagePainterDiscardsSnapshotsWithThePreviousBackground() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.SLIDE)
            val origin = EpubLocation("one.xhtml", progression = .1)
            val current = android.graphics.Bitmap.createBitmap(32, 48, android.graphics.Bitmap.Config.ARGB_8888)
            val next = android.graphics.Bitmap.createBitmap(32, 48, android.graphics.Bitmap.Config.ARGB_8888)
            host.onLocation(origin)
            val cache = prepared(host)
            cache.put(origin, current)
            next.recycle()
            host.pageBackground =
                androidx.compose.ui.graphics.painter.ColorPainter(androidx.compose.ui.graphics.Color.Red)
            assertNull(cache.current(origin))
            assertTrue(current.isRecycled)
            assertTrue(next.isRecycled)
            host.dispose()
        }
    }

    @Test fun paginatedEffectChangesKeepValidPagesButTypographyInvalidatesThem() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val origin = EpubLocation("one.xhtml", progression = .1)
            val next = origin.copy(progression = .2)
            val cache = prepared(host)
            val current = android.graphics.Bitmap.createBitmap(32, 48, android.graphics.Bitmap.Config.ARGB_8888)
            val neighbor = android.graphics.Bitmap.createBitmap(32, 48, android.graphics.Bitmap.Config.ARGB_8888)
            host.onLocation(origin)
            cache.put(origin, current)
            neighbor.recycle()
            for (effect in ReaderPageTurnEffect.entries.filterNot { it == ReaderPageTurnEffect.SCROLL }) {
                host.settings = host.settings.copy(pageTurnEffect = effect, pageTurnDurationMs = 400)
                assertTrue(host.layoutReady)
                assertSame(current, cache.current(origin))
                assertFalse(current.isRecycled)
            }
            host.settings = host.settings.copy(textSizeSp = 24f)
            assertNull(cache.current(origin))
            assertTrue(current.isRecycled)
            assertTrue(neighbor.isRecycled)
            host.dispose()
        }
    }

    @Test fun effectChangesDuringPendingTurnRestoreOnceAndKeepWarmPagesForRetry() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val origin = EpubLocation("one.xhtml", progression = .1)
            val next = origin.copy(progression = .2)
            val cache = prepared(host)
            val current = android.graphics.Bitmap.createBitmap(32, 48, android.graphics.Bitmap.Config.ARGB_8888)
            val neighbor = android.graphics.Bitmap.createBitmap(32, 48, android.graphics.Bitmap.Config.ARGB_8888)
            val published = mutableListOf<EpubLocation>()
            val restores = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.nativeTurn = { true }
            host.restore = {
                restores += it
                true
            }
            host.onLocation(origin)
            cache.put(origin, current)
            neighbor.recycle()
            assertTrue(host.turn(true))
            host.settings = host.settings.copy(pageTurnEffect = ReaderPageTurnEffect.FADE)
            host.settings = host.settings.copy(pageTurnEffect = ReaderPageTurnEffect.COVER)
            assertTrue(restores.isEmpty())
            host.onLocation(next)
            assertEquals(listOf(origin), restores)
            host.pageSettled(origin)
            assertFalse(host.isTurning)
            assertEquals(listOf(origin), published)
            assertSame(current, cache.current(origin))
            assertTrue("切换取消必须退还许可，下一次翻页继续使用缓存", host.turn(true))
            host.settings = host.settings.copy(textSizeSp = 24f)
            host.onLocation(next)
            host.pageSettled(origin)
            assertFalse(host.isTurning)
            assertNull("恢复过程中的正文变更不能保留旧像素", cache.current(origin))
            host.dispose()
        }
    }

    private fun prepared(host: EpubPageTurnHost): EpubPreparedPages =
        EpubPageTurnHost::class.java.getDeclaredField("prepared").apply {
            isAccessible = true
        }.get(host) as EpubPreparedPages

    @Test fun cancelledTurnRestoresFromEqualSettledEventAndAllowsImmediateRetry() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val origin = EpubLocation("one.xhtml", progression = .1)
            val next = origin.copy(progression = .2)
            val published = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.nativeTurn = { true }
            host.restore = { true }
            host.onLocation(origin)
            assertTrue(host.turn(true))
            host.onLocation(next)
            host.cancelTurn()
            host.pageSettled(origin)
            assertFalse("相同位置的 settled 回调必须结束回滚", host.isTurning)
            assertTrue("取消后应退还翻页许可，允许重新起手", host.turn(true))
            assertEquals(listOf(origin), published)
            host.dispose()
        }
    }

    @Test fun cancellationWaitsForNativeNavigationAndDoesNotRegrabRollback() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val origin = EpubLocation("one.xhtml", progression = .1)
            val next = origin.copy(progression = .2)
            val restores = mutableListOf<EpubLocation>()
            val published = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.nativeTurn = { true }
            host.restore = {
                restores += it
                true
            }
            host.onLocation(origin)
            assertTrue(host.turn(true))
            host.cancelTurn()
            assertTrue("不能在异步翻页到达前提交一个可能被当作 no-op 的恢复", restores.isEmpty())
            val time = SystemClock.uptimeMillis()
            fun input(action: Int, x: Float) {
                MotionEvent.obtain(time, time + 20, action, x, 200f, 0).also {
                    host.dispatchTouchEvent(it)
                    it.recycle()
                }
            }
            input(MotionEvent.ACTION_DOWN, 224f)
            input(MotionEvent.ACTION_MOVE, 100f)
            host.onLocation(next)
            assertEquals(listOf(origin), restores)
            host.pageSettled(origin)
            input(MotionEvent.ACTION_UP, 60f)
            assertFalse("恢复中起手的剩余 UP 不能重新触发翻页", host.isTurning)
            assertEquals(listOf(origin), published)
            assertTrue(host.turn(true))
            host.dispose()
        }
    }

    @Test fun oldPaginationCallbackCannotUnlockLayoutOrPublishItsTemporaryPosition() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.NONE)
            val original = EpubLocation("first.xhtml", progression = .6)
            val temporary = original.copy(progression = 0.0)
            val published = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.onLocation(original)
            host.settings = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
            host.onLocation(temporary)
            host.pageSettled(temporary)
            host.pageLoaded()
            assertFalse(host.layoutReady)
            assertFalse(host.turn(true))
            assertEquals(listOf(original), published)
            host.dispose()
        }
    }

    @Test fun failedRollbackRecreatesRendererAtAnchorAndQuarantinesLateTarget() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val original = EpubLocation("first.xhtml", progression = .1)
            val late = EpubLocation("second.xhtml", progression = .2)
            val published = mutableListOf<EpubLocation>()
            val recovered = mutableListOf<EpubLocation>()
            host.recover = recovered::add
            host.publish = published::add
            host.nativeTurn = { true }
            host.restore = { false }
            host.onLocation(original)
            assertTrue(host.turn(true))
            host.onLocation(late)
            host.cancelTurn()
            assertTrue("替换导航器前保持原页遮盖", host.isTurning)
            host.onLocation(late)
            assertEquals(listOf(original), recovered)
            assertEquals(listOf(original), published)
            assertFalse(host.turn(true))
            host.abandonForNavigation()
            host.onLocation(late)
            assertEquals(listOf(original, late), published)
            host.dispose()
        }
    }

    @Test fun speculativeNavigationNeverPublishesAndCancelRestoresOriginalLocator() = runBlocking {
        withContext(Dispatchers.Main) {
            for (effect in ReaderPageTurnEffect.entries.filterNot {
                it == ReaderPageTurnEffect.NONE || it == ReaderPageTurnEffect.SCROLL
            }) {
                val host = host(effect)
                val published = mutableListOf<EpubLocation>()
                val restored = mutableListOf<EpubLocation>()
                val original = EpubLocation("first.xhtml", progression = .1)
                host.publish = published::add
                host.restore = {
                    restored += it
                    host.onLocation(it)
                    true
                }
                host.nativeTurn = { true }
                host.onLocation(original)
                assertTrue(host.turn(true))
                assertTrue(host.isTurning)
                host.onLocation(EpubLocation("second.xhtml", progression = .0))
                assertEquals(listOf(original), published)
                host.cancelTurn()
                assertEquals(listOf(original), restored)
                assertEquals(listOf(original), published)
                assertFalse(host.isTurning)
                host.dispose()
            }
        }
    }

    @Test fun failedNavigationReleasesSnapshotsWithoutChangingReadingPosition() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val original = EpubLocation("last.xhtml", progression = .9)
            val published = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.nativeTurn = { false }
            host.onLocation(original)
            assertFalse(host.turn(true))
            assertFalse(host.isTurning)
            assertEquals(listOf(original), published)
            host.dispose()
        }
    }

    @Test fun explicitNoneEffectUsesImmediateNavigationWithoutSnapshotTransaction() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.NONE)
            var navigations = 0
            host.nativeTurn = {
                navigations++
                true
            }
            host.onLocation(EpubLocation("first.xhtml", progression = .1))
            assertTrue(host.turn(true))
            assertEquals(1, navigations)
            assertFalse(host.isTurning)
            host.dispose()
        }
    }

    @Test fun completedHandoffHonorsMinimumIntervalAndCanCompleteTheReverseTurn() = runBlocking {
        withContext(Dispatchers.Main) {
            var now = 0L
            val host = host(ReaderPageTurnEffect.COVER, ReaderTurnLimiter { now })
            val first = EpubLocation("one.xhtml", progression = .1)
            val second = first.copy(progression = .2)
            val published = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.nativeTurn = { true }
            host.onLocation(first)
            val complete = host.javaClass.getDeclaredMethod("complete").apply { isAccessible = true }
            assertTrue(host.turn(true))
            host.onLocation(second)
            complete.invoke(host)
            assertFalse(host.isTurning)
            now = 199
            assertFalse(host.turn(false))
            now = 200
            assertTrue(host.turn(false))
            host.onLocation(first)
            complete.invoke(host)
            assertFalse(host.isTurning)
            assertEquals(listOf(first, second, first), published)
            host.dispose()
        }
    }

    @Test fun noAnimationStillLimitsRapidRequestsAndDoesNotQueueThem() = runBlocking {
        withContext(Dispatchers.Main) {
            var now = 0L
            val host = host(ReaderPageTurnEffect.NONE, ReaderTurnLimiter { now })
            var navigations = 0
            host.nativeTurn = {
                navigations++
                true
            }
            host.onLocation(EpubLocation("first.xhtml", progression = .1))
            assertTrue(host.turn(true))
            now = 199
            repeat(20) { assertFalse(host.turn(true)) }
            assertEquals(1, navigations)
            now = 200
            assertEquals(1, navigations)
            assertTrue(host.turn(true))
            assertEquals(2, navigations)
            host.dispose()
        }
    }

    @Test fun delayedAndDiagonalDragsStayInSelectedEffectWhileSelectionRemainsProtected() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.NONE)
            val downTime = SystemClock.uptimeMillis() - 2_000
            val intercept = host.javaClass.getDeclaredMethod("interceptMove", MotionEvent::class.java)
                .apply { isAccessible = true }
            fun gesture(age: Long): Boolean {
                val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 224f, 200f, 0)
                host.dispatchTouchEvent(down)
                down.recycle()
                val move = MotionEvent.obtain(downTime, downTime + age, MotionEvent.ACTION_MOVE, 160f, 200f, 0)
                return (intercept.invoke(host, move) as Boolean).also { move.recycle() }
            }
            assertTrue("等待恢复不能把短拖动变成长按", gesture(30))
            assertTrue("慢拖不能泄漏到底层横划", gesture(1_000))
            host.selectionActive = true
            assertFalse("实际选文留给选区和选文手柄", gesture(1_000))
            host.selectionActive = false
            val diagonal = MotionEvent.obtain(downTime, downTime + 30, MotionEvent.ACTION_MOVE, 160f, 360f, 0)
            assertTrue("斜向拖动仍必须使用选择的翻页效果", intercept.invoke(host, diagonal) as Boolean)
            diagonal.recycle()
            host.dispose()
        }
    }

    @Test fun missingNavigationCallbackRequestsRecoveryOnceAndNeverPublishesPreview() = runBlocking {
        withContext(Dispatchers.Main) {
            val host = host(ReaderPageTurnEffect.COVER)
            val origin = EpubLocation("one.xhtml", progression = .1)
            val published = mutableListOf<EpubLocation>()
            val recovered = mutableListOf<EpubLocation>()
            host.publish = published::add
            host.recover = recovered::add
            host.nativeTurn = { true }
            host.onLocation(origin)
            assertTrue(host.turn(true))
            host.cancelTurn()
            val timeout = host.javaClass.getDeclaredField("cleanup").apply { isAccessible = true }.get(host) as Runnable
            repeat(3) { timeout.run() }
            host.onLocation(origin.copy(progression = .2))
            assertEquals(listOf(origin), recovered)
            assertEquals(listOf(origin), published)
            host.dispose()
        }
    }

    private fun host(
        effect: ReaderPageTurnEffect,
        limiter: ReaderTurnLimiter = ReaderTurnLimiter(),
    ): EpubPageTurnHost {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return EpubPageTurnHost(context, limiter).apply {
            settings = ReaderSettings(pageTurnEffect = effect)
            addView(View(context))
            measure(
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 320, 480)
        }
    }
}
