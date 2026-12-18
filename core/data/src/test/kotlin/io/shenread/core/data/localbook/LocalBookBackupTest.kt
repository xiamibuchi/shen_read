package io.shenread.core.data.localbook

import com.google.common.truth.Truth.assertThat
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.LocalDocumentEntity
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LocalBookBackupTest {
    @get:Rule val temp = TemporaryFolder()
    private fun archive(
        change: (TxtManifest) -> TxtManifest = { it },
        corrupt: Boolean = false,
        content: String = """
            |第一章 开始
            |正文😀
            |第二章 继续
            |尾部
        """.trimMargin(),
    ): File {
        val dir = temp.newFolder()
        val raw = File(dir, "original.bin").apply { writeText(content) }
        val body = File(dir, "content.utf8")
        val manifest = TxtFileCodec.normalize(raw, body, "UTF-8")
        val snapshot = LocalBookBackup.Snapshot(
            book = BookEntity("local:test", "测试", "", "loc_book", null, null, 0, 2, null, null, 0),
            document = LocalDocumentEntity(
                "local:test",
                manifest.revision,
                TxtFileCodec.hash(raw),
                "book.txt",
                "UTF-8",
                null,
                null,
            ),
            bookmarks = emptyList(),
            highlights = emptyList(),
            position = null,
        )
        if (corrupt) body.appendText("已损坏")
        val zip = temp.newFile()
        zip.outputStream().use { LocalBookBackup.write(snapshot, dir, change(manifest), it) {} }
        return zip
    }

    @Test fun validLongTextWithSentenceAlignedBlocksRestores() {
        val zip = archive(content = "第一章 开始\n" + "正文😀。\n".repeat(20000))
        assertThat(runCatching { LocalBookBackup.extract(zip, temp.newFolder()) {} }.isSuccess).isTrue()
    }

    @Test fun forgedBlockCharacterOffsetIsRejected() {
        val zip = archive(change = { m ->
            m.copy(
                blocks = m.blocks.mapIndexed { i, block ->
                    if (i == 0) block.copy(end = block.end + 1) else block
                },
            )
        })
        assertThat(runCatching { LocalBookBackup.extract(zip, temp.newFolder()) {} }.isFailure).isTrue()
    }

    @Test fun damagedBodyIsRejectedBeforeRestoration() {
        val result = runCatching { LocalBookBackup.extract(archive(corrupt = true), temp.newFolder()) {} }
        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message).contains("正文校验失败")
    }

    @Test fun forgedCharacterOffsetsAreRejectedEvenWithCorrectBodyHash() {
        val zip = archive(change = { m ->
            m.copy(
                chapters = m.chapters.mapIndexed { i, c ->
                    if (i == 0) c.copy(end = c.end + 1) else c
                },
            )
        })
        val result = runCatching { LocalBookBackup.extract(zip, temp.newFolder()) {} }
        assertThat(result.isFailure).isTrue()
        assertThat(result.exceptionOrNull()?.message).contains("字符与字节索引不匹配")
    }

    @Test fun arbitraryZipIsNotAcceptedAsTextOrExtractedByArchivePath() {
        val zip = temp.newFile()
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry("../outside.txt"))
            it.write("不能写出目录".toByteArray())
            it.closeEntry()
        }
        val destination = temp.newFolder()
        assertThat(runCatching { LocalBookBackup.extract(zip, destination) {} }.isFailure).isTrue()
        assertThat(File(destination.parentFile, "outside.txt").exists()).isFalse()
    }
}
