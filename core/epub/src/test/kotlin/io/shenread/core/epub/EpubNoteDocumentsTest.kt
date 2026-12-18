package io.shenread.core.epub

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class EpubNoteDocumentsTest {
    @Test fun safeSemanticFormatRubyTableSpansAndRelativeLinksSurvive() {
        val safe = Jsoup.parseBodyFragment(
            EpubNoteDocuments.sanitize(
                """
            <aside id='note'><p><b>粗体</b><i>斜体</i><sup>2</sup>
            <ruby>漢<rt>hàn</rt></ruby><a href='../chapter.xhtml#back'>返回</a></p>
            <table><tr><th colspan='2'>标题</th></tr><tr><td rowspan='2'>甲</td><td>乙</td></tr></table>
            <a href='https://example.org/info'>外链</a><pre> a  b</pre></aside>
        """,
                "text/notes.xhtml#note",
            ),
        )
        assertEquals("hàn", safe.selectFirst("ruby rt")!!.text())
        assertEquals("2", safe.selectFirst("th")!!.attr("colspan"))
        assertEquals("2", safe.selectFirst("td")!!.attr("rowspan"))
        assertEquals(2, safe.select(".reader-note-scroll").size)
        assertEquals("chapter.xhtml#back", EpubNoteUrls.linkTarget(safe.selectFirst("a")!!.attr("href")))
        assertEquals("https://example.org/info", safe.select("a")[1].attr("href"))
    }

    @Test fun activeContentFilesAndRemoteImagesAreNeverEmbedded() {
        val safe = EpubNoteDocuments.sanitize(
            """
            <script>alert(1)</script><iframe src='file:///secret'></iframe>
            <a href='javascript:alert(1)' onclick='evil()'>链接</a>
            <img src='https://example.org/track' alt='外部图'><img src='../img.png' onerror='evil()'>
        """,
            "text/n.xhtml#n",
        )
        assertFalse(safe.contains("script"))
        assertFalse(safe.contains("iframe"))
        assertFalse(safe.contains("onclick"))
        assertFalse(safe.contains("onerror"))
        assertFalse(safe.contains("example.org"))
        assertTrue(safe.contains("外部图"))
        assertTrue(safe.contains(EpubNoteUrls.ORIGIN + "img.png"))
        assertNull(EpubNoteUrls.resolve("text/n.xhtml#n", "file:///secret"))
        assertNull(EpubNoteUrls.resolve("text/n.xhtml#n", EpubNoteUrls.ORIGIN + "x?query=bad"))
    }

    @Test fun roleAndEpubSemanticNotesAreRecognizedWithoutGuessingNormalAnchors() {
        for (attribute in listOf("epub:type='footnote'", "role='doc-endnote'", "class='footnote'")) {
            assertTrue(
                EpubNoteDocuments.isNote(
                    Jsoup.parseBodyFragment("<aside " + attribute + ">内容</aside>")
                        .selectFirst("aside")!!,
                ),
            )
        }
        assertFalse(EpubNoteDocuments.isNote(Jsoup.parseBodyFragment("<h2 id='note1'>章节</h2>").selectFirst("h2")!!))
    }
}
