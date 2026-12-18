package io.shenread.feature.reader

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.feature.reader.page.PaginatedTextView
import org.junit.Assert.*
import org.junit.Test

class ReaderReflowTest {
    @Test fun twoColumnsHaveDistinctHitTargetsAndKeepCharacterAnchorAcrossFontsAndPortrait() {
        val view = reader("双栏正文与选字验证，原始字符坐标保持不变。😀\n".repeat(2000))
        onMain {
            view.style = view.style.copy(columns = 2)
            view.layout(0, 0, 1600, 1000)
        }
        awaitLayout(view)
        onMain {
            assertTrue(view.offsetAt(100f, 80f) < view.offsetAt(1000f, 80f))
            view.seekToOffset(6000)
        }
        for (size in listOf(12f, 18f, 24f, 32f)) {
            onMain { view.style = view.style.copy(textSizeSp = size) }
            awaitLayout(view)
            onMain {
                assertEquals(6000, view.currentReadingOffset())
                assertEquals(view.pageOfOffset(6000), view.currentPage)
                val left = view.offsetAt(100f, 80f)
                val right = view.offsetAt(1000f, 80f)
                assertTrue("右栏不能重复左栏正文", right > left)
                view.applySelection(right, right + 2)
                assertTrue(view.selection!!.first >= right)
                view.clearSelection()
                view.style = view.style.copy(columns = 1)
                view.layout(0, 0, 600, 1100)
            }
            awaitLayout(view)
            onMain {
                assertEquals(6000, view.currentReadingOffset())
                assertEquals(view.pageOfOffset(6000), view.currentPage)
                view.style = view.style.copy(columns = 2)
                view.layout(0, 0, 1600, 1000)
            }
            awaitLayout(view)
        }
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun awaitLayout(view: PaginatedTextView) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadline) {
            var ready = false
            onMain { ready = !view.isPaginating && view.pageCount > 0 }
            if (ready) return
            Thread.sleep(10)
        }
        fail("分页未在期限内完成")
    }

    private fun reader(text: String): PaginatedTextView {
        lateinit var view: PaginatedTextView
        onMain {
            view = PaginatedTextView(ApplicationProvider.getApplicationContext<Context>())
            view.text = text
            view.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 600, 900)
        }
        awaitLayout(view)
        return view
    }

    @Test fun fontAndViewportChangesKeepOriginalCharacterOnVisiblePage() {
        val view = reader("这是分页测试。😀正文继续。\n".repeat(300))
        var anchor = 0
        onMain {
            view.seekToPage(view.pageOfOffset(2000))
            anchor = view.currentPageStartOffset()
            view.style = view.style.copy(
                textSizeSp = 24f,
                paragraphBeforePx = 12f,
                paragraphAfterPx = 20f,
                paragraphIndent = "",
                typeface = android.graphics.Typeface.create(
                    android.graphics.Typeface.SERIF,
                    android.graphics.Typeface.BOLD,
                ),
            )
        }
        awaitLayout(view)
        onMain {
            assertEquals(view.pageOfOffset(anchor), view.currentPage)
            view.layout(0, 0, 800, 600)
        }
        awaitLayout(view)
        onMain { assertEquals(view.pageOfOffset(anchor), view.currentPage) }
    }

    @Test fun repeatedReflowAndFontFallbackNeverReplaceTheStableReadingAnchorWithAnEarlierPageBoundary() {
        val view = reader("原始字符😀。\n".repeat(3000))
        val original = view.style
        var anchor = 0
        var page = 0
        onMain {
            view.seekToPage(5)
            page = view.currentPage
            anchor = view.currentReadingOffset()
            view.style = original.copy(textSizeSp = 27f, paragraphAfterPx = 17f)
        }
        awaitLayout(view)
        onMain {
            assertEquals(anchor, view.currentReadingOffset())
            assertEquals(view.pageOfOffset(anchor), view.currentPage)
            view.style = original
        }
        awaitLayout(view)
        onMain {
            assertEquals(page, view.currentPage)
            assertEquals(anchor, view.currentReadingOffset())
            view.seekToOffset(anchor + 7)
            assertEquals(anchor + 7, view.currentReadingOffset())
            view.style = original.copy(textSizeSp = 22f)
        }
        awaitLayout(view)
        onMain { assertEquals(anchor + 7, view.currentReadingOffset()) }
    }

    @Test fun selectionOnSecondPageUsesThatPageAndKeepsGraphemesWhole() {
        val view = reader("普通正文。\n".repeat(200) + "😀e\u0301尾部")
        onMain {
            assertTrue(view.pageCount > 1)
            view.seekToPage(1)
            assertEquals(view.currentPageStartOffset(), view.offsetAt(0f, 1f))
            val emoji = view.text.indexOf("😀")
            view.applySelection(emoji + 1, emoji + 2)
            assertEquals("😀", view.text.substring(view.selection!!.first, view.selection!!.last + 1))
            view.applySelection(emoji + 3, emoji + 4)
            assertEquals("e\u0301", view.text.substring(view.selection!!.first, view.selection!!.last + 1))
        }
    }

    @Test fun rapidReflowKeepsAnchorAndOnlyNewestLayoutIsCommitted() {
        val view = reader("长正文😀。\n".repeat(3000))
        var anchor = 0
        onMain {
            view.seekToPage(view.pageOfOffset(5000))
            anchor = view.currentPageStartOffset()
            view.style = view.style.copy(textSizeSp = 30f)
            view.style = view.style.copy(textSizeSp = 16f)
            view.style = view.style.copy(textSizeSp = 26f)
        }
        awaitLayout(view)
        onMain {
            assertEquals(view.pageOfOffset(anchor), view.currentPage)
            val pages = view.pageCount
            view.style = view.style.copy(textColorArgb = android.graphics.Color.RED)
            assertFalse(view.isPaginating)
            assertEquals(pages, view.pageCount)
        }
    }
}
