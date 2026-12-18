package io.shenread.app

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun fixedPageEpubFixture(file: File, title: String, pageCount: Int = 2): File {
    ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(name: String, text: String, stored: Boolean = false) {
            val bytes = text.toByteArray()
            zip.putNextEntry(
                ZipEntry(name).apply {
                    if (stored) {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        crc = CRC32().apply { update(bytes) }.value
                    }
                },
            )
            zip.write(bytes)
            zip.closeEntry()
        }
        entry("mimetype", "application/epub+zip", stored = true)
        entry(
            "META-INF/container.xml",
            """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>""",
        )
        entry(
            "OEBPS/content.opf",
            """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
              <dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title><dc:language>zh</dc:language>
              <meta property="dcterms:modified">2026-11-09T00:00:00Z</meta>
              <meta property="rendition:layout">pre-paginated</meta>
              <meta property="rendition:spread">none</meta>
            </metadata>
            <manifest>${(1..pageCount).joinToString("") {
                "<item id='p$it' href='ch$it.xhtml' media-type='application/xhtml+xml'/>"
            }}
              <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest>
            <spine>${(1..pageCount).joinToString("") { "<itemref idref='p$it'/>" }}</spine></package>""",
        )
        entry(
            "OEBPS/nav.xhtml",
            """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <head><title>目录</title></head><body><nav epub:type="toc"><ol>
            <li><a href="ch1.xhtml">第一页</a></li><li><a href="ch2.xhtml">第二页</a></li>
            </ol></nav></body></html>""",
        )
        for (index in 1..pageCount) {
            entry(
                "OEBPS/ch$index.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Fixed $index</title>
                <meta name="viewport" content="width=600,height=800"/>
                <style>body { margin:40px; background:white; color:black; font:32px sans-serif; }</style>
                </head><body><h1>Fixed page $index</h1><p>固定页面文字与阅读位置。</p>
                <p>Page turn and position restoration fixture.</p></body></html>""",
            )
        }
    }
    return file
}
