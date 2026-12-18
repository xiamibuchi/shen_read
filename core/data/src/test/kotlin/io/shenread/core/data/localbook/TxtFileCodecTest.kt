package io.shenread.core.data.localbook

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset

class TxtFileCodecTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun source(text: String, charset: String = "UTF-8"): File =
        temporary.newFile().apply { writeBytes(text.toByteArray(Charset.forName(charset))) }
    private fun normalize(file: File, charset: String = "UTF-8"): Pair<File, TxtManifest> {
        val output = temporary.newFile()
        return output to TxtFileCodec.normalize(file, output, charset)
    }

    // This fixture distinguishes carriage returns and line feeds explicitly.
    @Suppress("StringShouldBeRawString")
    @Test
    fun mixedNewlinesPreserveAllTextAndCorrectChapterStarts() {
        val expected = """
            |前言
            |第一章 开始
            |正文😀
            |第二章 继续
            |尾部
        """.trimMargin()
        val (output, index) = normalize(source("前言\r\n第一章 开始\r正文😀\r\n第二章 继续\n尾部"))
        assertThat(output.readText()).isEqualTo(expected)
        assertThat(index.chapters.map { it.title }).containsExactly("前言", "第一章 开始", "第二章 继续").inOrder()
        for (chapter in index.chapters) {
            assertThat(
                TxtFileCodec.read(output, index, chapter.start, chapter.end),
            ).isEqualTo(expected.substring(chapter.start.toInt(), chapter.end.toInt()))
        }
    }

    @Test fun literalMarkupIsNeverCleanedOrClassifiedAsImages() {
        val text = "<p>这不是网页</p> &nbsp; <img> ![字面文本]"
        val (output, index) = normalize(source(text))
        assertThat(output.readText()).isEqualTo(text)
        assertThat(index.chapters).hasSize(1)
    }

    @Test fun detectsChineseEncodingsAndBomlessUnicode() {
        val simplified = """
            |第一章 山间清晨
            |清晨的阳光照进窗户，远处传来鸟鸣声。读者继续阅读，故事从这里展开。
            |第二章 夜雨
            |窗外大雨，屋内灯火通明。
        """.trimMargin().repeat(80)
        val traditional = """
            |第一章 山間清晨
            |清晨的陽光照進窗戶，遠處傳來鳥鳴聲。讀者繼續閱讀，故事從這裡展開。
            |第二章 夜雨
            |窗外大雨，屋內燈火通明。
        """.trimMargin().repeat(80)
        for (encoding in listOf("UTF-8", "GBK", "GB18030", "Big5", "UTF-16LE", "UTF-16BE")) {
            val original = if (encoding == "Big5") traditional else simplified
            check(Charset.forName(encoding).newEncoder().canEncode(original))
            val input = source(original, encoding)
            val detected = TxtFileCodec.detect(input)
            val (output, _) = normalize(input, detected)
            assertThat(output.readText()).isEqualTo(original)
        }
    }

    @Test fun bomIsRemovedExactlyOnce() {
        for (encoding in listOf("UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE")) {
            val input = source("\uFEFF第一章 起始\n正文\uFEFF末尾", encoding)
            assertThat(TxtFileCodec.detect(input)).isEqualTo(encoding)
            assertThat(normalize(input, encoding).first.readText()).isEqualTo("第一章 起始\n正文\uFEFF末尾")
        }
    }

    @Test fun strictDecoderRejectsInvalidTailBeyondPreview() {
        val input = source("正文".repeat(10000))
        input.appendBytes(byteArrayOf(0xC3.toByte()))
        assertThat(TxtFileCodec.preview(input, "UTF-8")).isNotEmpty()
        val result = runCatching { normalize(input) }
        assertThat(result.isFailure).isTrue()
    }

    @Test fun noTitleHundredMiBFileIsIndexedAndReadInBoundedWindows() {
        val input = temporary.newFile()
        val part = "正文😀没有换行".repeat(1000).toByteArray()
        input.outputStream().buffered().use { output ->
            repeat((100 * 1024 * 1024 / part.size) + 1) { output.write(part) }
        }
        val started = System.nanoTime()
        val (output, manifest) = normalize(input)
        assertThat(manifest.chapters).hasSize(1)
        assertThat(manifest.chapters.single().title).isEqualTo("全文")
        assertThat(manifest.blocks.size).isGreaterThan(1000)
        assertThat(manifest.blocks.maxOf { it.byteEnd - it.byteStart }).isAtMost(65539L)
        assertThat(TxtFileCodec.hash(output)).isEqualTo(TxtFileCodec.hash(input))
        for (block in manifest.blocks.filterIndexed { i, _ -> i % 100 == 0 }) {
            val text = TxtFileCodec.read(output, manifest, block.start, block.end)
            assertThat(text.length.toLong()).isEqualTo(block.end - block.start)
            assertThat(Character.isLowSurrogate(text.first())).isFalse()
            assertThat(Character.isHighSurrogate(text.last())).isFalse()
            assertThat(text).doesNotContain("\uFFFD")
        }
        println(
            "TXT benchmark: bytes=${input.length()}, ms=${(System.nanoTime() - started) / 1000000}, blocks=${manifest.blocks.size}",
        )
    }

    @Test fun chapterRulesDoNotMistakeBodyAndNumericListsForHeadings() {
        val (_, manifest) = normalize(
            source(
                """
            |第一章 开始
            |第二章正文。
            |1. 列表
            |2. 列表
            |第二章 继续
            |尾部
                """.trimMargin(),
            ),
        )
        assertThat(manifest.chapters.map { it.title }).containsExactly("第一章 开始", "第二章 继续").inOrder()
    }

    @Test fun reindexChangesOnlyDirectoryAndKeepsCanonicalPositions() {
        val (output, original) = normalize(
            source(
                """
            |第一章 开始
            |正文
            |第二章 继续
            |正文
                """.trimMargin(),
            ),
        )
        val rebuilt = TxtFileCodec.reindex(output, original, "WHOLE") {}
        assertThat(rebuilt.revision).isEqualTo(original.revision)
        assertThat(rebuilt.blocks).isEqualTo(original.blocks)
        assertThat(rebuilt.chapters).hasSize(1)
    }

    @Test fun cancellationAbortsBeforePublishing() {
        var checks = 0
        val input = source("正文".repeat(100000))
        val result = runCatching {
            TxtFileCodec.normalize(input, temporary.newFile(), "UTF-8") {
                if (++checks >=
                    2
                ) {
                    throw kotlinx.coroutines.CancellationException()
                }
            }
        }
        assertThat(result.exceptionOrNull()).isInstanceOf(kotlinx.coroutines.CancellationException::class.java)
    }

    @Test fun emptyWhitespaceAndBinaryInputsAreRejected() {
        for (text in listOf("", " \r\n　\t", "abc\u0000def")) {
            assertThat(
                runCatching {
                    normalize(source(text))
                }.isFailure,
            ).isTrue()
        }
        val pdf = source("%PDF-1.4 binary document")
        assertThat(runCatching { TxtFileCodec.detect(pdf) }.isFailure).isTrue()
    }

    @Test fun encodingDetectionSamplesBeyondAsciiHeader() {
        val original = "A".repeat(70000) + "清晨的阳光照进窗户，远处传来鸟鸣声。读者继续阅读，故事从这里展开。".repeat(4000)
        val file = source(original, "GB18030")
        val detected = TxtFileCodec.detect(file)
        assertThat(normalize(file, detected).first.readText()).isEqualTo(original)
    }

    @Test fun paragraphCheckpointsAndStreamingDigestPreserveAllText() {
        val text = "正文😀e\u0301。\n".repeat(20000)
        val (file, manifest) = normalize(source(text))
        assertThat(manifest.revision).isEqualTo(TxtFileCodec.hash(file))
        val reconstructed = manifest.blocks.joinToString("") { TxtFileCodec.read(file, manifest, it.start, it.end) }
        assertThat(reconstructed).isEqualTo(text)
        assertThat(manifest.blocks.dropLast(1).all { text[it.end.toInt() - 1] in "。\n" }).isTrue()
    }
}
