package io.shenread.feature.bookshelf.downloads

import com.google.common.truth.Truth.assertThat
import io.shenread.sync.work.BookDownloadTask
import io.shenread.sync.work.DownloadState
import org.junit.Test
import java.util.UUID

class DownloadTaskDetailsTest {
    private val task = BookDownloadTask(UUID.randomUUID(), "book", DownloadState.WAITING, 0, 0, 0, 8, 1)

    @Test fun `queued task shows local catalogue count before worker has progress`() {
        assertThat(downloadChapterLabel(NamedBookDownload(task, "书", totalChapters = 120)))
            .isEqualTo("章节：已完成 0 / 共 120 章")
        assertThat(downloadChapterLabel(NamedBookDownload(task, "书"))).isEqualTo("章节：目录尚未获取")
    }

    @Test fun `failed chapters do not count as completed downloads`() {
        val book = NamedBookDownload(task.copy(completed = 10, total = 120, failed = 2), "书")
        assertThat(downloadChapterLabel(book)).isEqualTo("章节：已完成 8 / 共 120 章 · 失败 2 章")
    }

    @Test fun `partial cache is not presented as the whole book size`() {
        val book = NamedBookDownload(task, "书", totalChapters = 120, cachedBytes = 2048)
        assertThat(downloadBookSizeLabel(book)).isEqualTo("已缓存：2.0 KB · 总大小未知")
        assertThat(downloadBookSizeLabel(book.copy(hasCompleteCache = true)))
            .isEqualTo("总大小：2.0 KB（当前缓存）")
    }

    @Test fun `file sizes distinguish unknown length from an empty file`() {
        assertThat(downloadFileSizeLabel(512, -1)).isEqualTo("已下载：512 B · 总大小：未知")
        assertThat(downloadFileSizeLabel(0, 0)).isEqualTo("已下载：0 B · 总大小：0 B")
    }

    @Test fun `size units retain small chapters and support large media`() {
        assertThat(formatDownloadBytes(0)).isEqualTo("0 B")
        assertThat(formatDownloadBytes(1023)).isEqualTo("1023 B")
        assertThat(formatDownloadBytes(1024)).isEqualTo("1.0 KB")
        assertThat(formatDownloadBytes(1_048_576)).isEqualTo("1.0 MB")
        assertThat(formatDownloadBytes(1_073_741_824)).isEqualTo("1.0 GB")
    }
}
