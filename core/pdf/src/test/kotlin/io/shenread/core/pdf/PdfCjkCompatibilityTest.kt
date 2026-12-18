package io.shenread.core.pdf

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class PdfCjkCompatibilityTest {
    @Test fun foldsOnlyOneToOneCjkAliasesAndRetainsEveryNativeIndex() {
        val raw = "中文搜索 中⽂搜索 神①Ａﬃ 句读。"
        val folded = PdfCjkCompatibility.fold(raw)
        assertEquals("中文搜索 中文搜索 神①Ａﬃ 句读。", folded)
        assertEquals(raw.length, folded.length)
        assertEquals(raw.indexOf("中⽂搜索"), folded.lastIndexOf("中文搜索"))
        assertTrue(PdfCjkCompatibility.applies("文"))
        assertTrue(PdfCjkCompatibility.applies("⽂"))
        assertFalse(PdfCjkCompatibility.applies("needle①Ａﬃ"))
    }

    @Test fun scanVisitsNativeIndicesOnceAndChecksCancellationInBoundedIntervals() {
        var reads = 0
        var checks = 0
        val text = PdfCjkCompatibility.read(600, { checks++ }) { index ->
            assertEquals(reads++, index)
            if (index == 300) '⽂' else 'x'
        }
        assertEquals(600, reads)
        assertTrue(checks >= 3)
        assertEquals('文', text[300])
        assertThrows(CancellationException::class.java) {
            PdfCjkCompatibility.read(600, {
                throw CancellationException()
            }) { error("Must not read after cancellation") }
        }
    }
}
