package io.shenread.core.epub

import io.shenread.core.model.book.PublicationField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubPublicationDetailsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun epub3PreservesModifiedDateMultipleAuthorsAndCustomMetadata() {
        val file =
            epub(
                """
            <dc:title>书名</dc:title><dc:creator id="a">作者甲</dc:creator><dc:creator>作者乙</dc:creator>
            <dc:publisher>出版社</dc:publisher><dc:language>zh-CN</dc:language>
            <dc:date>2020-01-02</dc:date><meta property="dcterms:modified">2026-11-14T08:30:00Z</meta>
            <meta refines="#a" property="role">aut</meta><meta name="calibre:series" content="丛书"/>
            <dc:description>完整简介</dc:description><dc:rights>版权信息</dc:rights>
            <meta property="custom:edition">第三版</meta>
                """.trimIndent(),
            )
        val fields = EpubPublicationDetails.read(file)
        assertEquals(listOf("作者甲", "作者乙"), fields.filter { it.key == "creator" }.map { it.value })
        assertTrue(fields.contains(PublicationField("dcterms:modified", "2026-11-14T08:30:00Z")))
        assertTrue(fields.contains(PublicationField("date", "2020-01-02")))
        assertTrue(fields.contains(PublicationField("calibre:series", "丛书")))
        assertTrue(fields.contains(PublicationField("custom:edition", "第三版")))
        assertTrue(fields.none { it.key == "role" })
    }

    @Test fun epub2DatesRemainDistinct() {
        val file =
            epub(
                """
            <dc:date opf:event="creation">2019</dc:date>
            <dc:date opf:event="modification">2025-02-03</dc:date>
            <dc:date opf:event="publication">2020</dc:date><dc:identifier>urn:isbn:123</dc:identifier>
                """.trimIndent(),
            )
        assertEquals(
            listOf("date:creation", "date:modification", "date:publication", "identifier"),
            EpubPublicationDetails.read(file).map { it.key },
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun oversizedPackageIsRejectedBeforeParsing() {
        EpubPublicationDetails.read(epub("<dc:description>" + "x".repeat(4 * 1024 * 1024) + "</dc:description>"))
    }

    private fun epub(metadata: String): File = temporary.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(path: String, text: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            entry(
                "META-INF/container.xml",
                """<container><rootfiles><rootfile
                full-path="OPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
            )
            entry(
                "OPS/package.opf",
                """<package xmlns:dc="http://purl.org/dc/elements/1.1/"
                xmlns:opf="http://www.idpf.org/2007/opf"><metadata>$metadata</metadata></package>""",
            )
        }
    }
}
