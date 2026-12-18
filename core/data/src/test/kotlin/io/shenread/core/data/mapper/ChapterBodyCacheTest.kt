package io.shenread.core.data.mapper

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.book.LocalPage
import io.shenread.core.model.book.LocalPageFormat
import org.junit.Assert.assertThrows
import org.junit.Test

class ChapterBodyCacheTest {
    @Test fun pdfOriginalIsNeverSerializedAsRemoteChapterContent() {
        val page = LocalPage("pdf-page:0", 0, 3, "revision", LocalPageFormat.PDF)
        assertThrows(IllegalStateException::class.java) {
            ChapterBodyCache.encode(ChapterBody.Pdf("/private/original", page))
        }
    }

    @Test
    fun `media metadata and image order survive disk roundtrip`() {
        listOf(
            ChapterBody.Text("正文"),
            ChapterBody.Text("shenread:body:v1:正文中恰好出现缓存前缀"),
            ChapterBody.Media(
                "https://x/a?a=1&amp;b=2",
                lyric = "[00:01]歌词",
                headers = mapOf("Referer" to "https://x/book"),
            ),
            ChapterBody.Media("https://x/v", video = true, danmaku = "弹幕"),
            ChapterBody.Images(listOf("https://x/2", "https://x/1")),
            ChapterBody.File("https://x/book.zip"),
        ).forEach { assertThat(ChapterBodyCache.decode(ChapterBodyCache.encode(it))).isEqualTo(it) }
        assertThat(ChapterBodyCache.decode("legacy plain text")).isEqualTo(ChapterBody.Text("legacy plain text"))
        assertThat(ChapterBodyCache.decode("""shenread:body:v1:{"kind":"media","url":"https://x/a","video":false}"""))
            .isEqualTo(ChapterBody.Media("https://x/a"))
        assertThat(ChapterBodyCache.decode("shenread:body:v1:corrupted")).isNull()
    }
}
