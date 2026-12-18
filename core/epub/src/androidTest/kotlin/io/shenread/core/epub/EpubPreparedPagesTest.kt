package io.shenread.core.epub

import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class EpubPreparedPagesTest {
    @Test fun idlePreparationCapturesOnlyOneCurrentViewportAndKeepsTheStableLocation() = runBlocking {
        withContext(Dispatchers.Main) {
            val origin = EpubLocation("one.xhtml", progression = .1)
            var captures = 0
            val cache = EpubPreparedPages(View(ApplicationProvider.getApplicationContext()), { true }, { it() }, {
                captures++
                Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
            })
            cache.stable(origin)
            repeat(10) { cache.warm() }
            assertEquals(1, captures)
            val bitmap = requireNotNull(cache.current(origin))
            assertTrue(cache.owns(bitmap))
            assertNull(cache.current(origin.copy(progression = .2)))
            cache.clear()
            assertTrue(bitmap.isRecycled)
        }
    }

    @Test fun aTouchDisarmsAnOutstandingCaptureWithoutWaitingForAnyNavigation() = runBlocking {
        withContext(Dispatchers.Main) {
            val callbacks = ArrayDeque<() -> Unit>()
            var captures = 0
            val cache =
                EpubPreparedPages(View(ApplicationProvider.getApplicationContext()), { true }, { callbacks.add(it) }, {
                    captures++
                    Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
                })
            val origin = EpubLocation("one.xhtml")
            cache.stable(origin)
            cache.warm()
            val event = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
            cache.touch(event)
            event.recycle()
            callbacks.removeFirst().invoke()
            assertEquals(0, captures)
            assertNull(cache.current(origin))
            cache.clear()
        }
    }

    @Test fun lateVisualCallbacksCannotCaptureAnotherResourceOrAnInvalidatedLayout() = runBlocking {
        withContext(Dispatchers.Main) {
            val callbacks = ArrayDeque<() -> Unit>()
            var captures = 0
            val cache =
                EpubPreparedPages(View(ApplicationProvider.getApplicationContext()), { true }, { callbacks.add(it) }, {
                    captures++
                    Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
                })
            cache.stable(EpubLocation("one.xhtml"))
            cache.warm()
            val next = EpubLocation("two.xhtml")
            cache.stable(next)
            cache.warm()
            callbacks.removeFirst().invoke()
            assertEquals(0, captures)
            callbacks.removeFirst().invoke()
            assertNotNull(cache.current(next))
            assertEquals(1, captures)
            cache.clear()
        }
    }

    @Test fun invalidationCanTransferTheCurrentBitmapToAnActualTurn() = runBlocking {
        withContext(Dispatchers.Main) {
            val origin = EpubLocation("one.xhtml")
            val cache = EpubPreparedPages(View(ApplicationProvider.getApplicationContext()), { true }, { it() }, {
                Bitmap.createBitmap(32, 48, Bitmap.Config.ARGB_8888)
            })
            cache.stable(origin)
            cache.warm()
            val bitmap = requireNotNull(cache.current(origin))
            cache.clear(setOf(bitmap))
            assertFalse(bitmap.isRecycled)
            assertFalse(cache.owns(bitmap))
            cache.warm()
            assertNull(cache.current(origin))
            bitmap.recycle()
        }
    }
}
