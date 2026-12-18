package io.shenread.core.data.localbook

import io.shenread.core.model.book.EpubLocation
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class EpubCorrectionCodecTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun chapterEditPreservesInlineFormattingLinksAndUntouchedAssets() {
        val source = fixture("<p id='p1'>前文<em>错字</em><a href='other.xhtml#x'>链接</a>尾文</p>")
        val codec = EpubCorrectionCodec(source, "OPS/ch.xhtml")
        val parts = codec.parts(null)
        val output = folder.newFile()
        codec.rewrite(parts, parts.map { it.text.replace("错字", "正确文字") }, output)
        ZipFile(output).use { zip ->
            assertEquals("mimetype", zip.entries().nextElement().name)
            assertEquals(ZipEntry.STORED, zip.getEntry("mimetype").method)
            val html = zip.getInputStream(zip.getEntry("OPS/ch.xhtml")).reader().readText()
            val parsed = Jsoup.parse(html, "", Parser.xmlParser())
            assertEquals("正确文字", parsed.selectFirst("em")!!.text())
            assertEquals("other.xhtml#x", parsed.selectFirst("a")!!.attr("href"))
            assertEquals("p1", parsed.selectFirst("p")!!.id())
            assertArrayEquals(byteArrayOf(1, 2, 3), zip.getInputStream(zip.getEntry("OPS/picture.png")).readBytes())
            assertTrue(html.contains("UTF-8"))
        }
        assertTrue(
            ZipFile(source).use { zip ->
                zip.getInputStream(zip.getEntry("OPS/ch.xhtml")).reader().readText().contains("错字")
            },
        )
    }

    @Test fun selectionCrossingInlineTagsChangesTextWithoutRemovingTags() {
        val source = fixture("<p>甲<em>错</em><strong>字</strong>乙</p>")
        val codec = EpubCorrectionCodec(source, "OPS/ch.xhtml#p")
        val parts = codec.parts(EpubLocation("OPS/ch.xhtml", highlight = "错字", before = "甲", after = "乙"))
        val output = folder.newFile()
        codec.rewrite(parts, listOf("正确😀"), output)
        val parsed = ZipFile(output).use { zip ->
            Jsoup.parse(zip.getInputStream(zip.getEntry("OPS/ch.xhtml")).reader().readText(), "", Parser.xmlParser())
        }
        assertEquals("甲正确😀乙", parsed.selectFirst("p")!!.text())
        assertNotNull(parsed.selectFirst("em"))
        assertNotNull(parsed.selectFirst("strong"))
    }

    @Test fun ambiguousSelectionIsRejectedRatherThanEditingFirstOccurrence() {
        val codec = EpubCorrectionCodec(fixture("<p>重复</p><p>重复</p>"), "OPS/ch.xhtml")
        assertTrue(runCatching { codec.parts(EpubLocation("OPS/ch.xhtml", highlight = "重复")) }.isFailure)
    }

    @Test fun correctionsOnBothSidesLeaveEmphasizedLinkTextInItsOriginalNodes() {
        val codec = EpubCorrectionCodec(fixture("<p>错字<em>重点</em><a href='#x'>链接</a>错字</p>"), "OPS/ch.xhtml")
        val parts = codec.parts(null)
        val output = folder.newFile()
        codec.rewrite(parts, parts.map { it.text.replace("错字", "正字") }, output)
        ZipFile(output).use { zip ->
            val parsed = Jsoup.parse(
                zip.getInputStream(zip.getEntry("OPS/ch.xhtml")).reader().readText(),
                "",
                Parser.xmlParser(),
            )
            assertEquals("重点", parsed.selectFirst("em")!!.text())
            assertEquals("链接", parsed.selectFirst("a")!!.text())
            assertEquals("正字重点链接正字", parsed.selectFirst("p")!!.text())
        }
    }

    @Test fun literalMarkupIsEscapedAsText() {
        val codec = EpubCorrectionCodec(fixture("<p>原文</p>"), "OPS/ch.xhtml")
        val output = folder.newFile()
        codec.rewrite(codec.parts(null), listOf("<script>文字</script> &"), output)
        ZipFile(output).use { zip ->
            val html = zip.getInputStream(zip.getEntry("OPS/ch.xhtml")).reader().readText()
            assertFalse(html.contains("<script>"))
            assertTrue(html.contains("&lt;script&gt;"))
        }
    }

    private fun fixture(body: String): File = folder.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            mapOf(
                "mimetype" to "application/epub+zip".toByteArray(),
                "META-INF/container.xml" to "<container/>".toByteArray(),
                "OPS/ch.xhtml" to (
                    "<?xml version='1.0' encoding='UTF-8'?>" +
                        "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>测试</title></head><body>" + body +
                        "</body></html>"
                    ).toByteArray(),
                "OPS/picture.png" to byteArrayOf(1, 2, 3),
            ).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }
}
