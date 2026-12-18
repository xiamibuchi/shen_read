package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Valid EPUB 2/3 containers, real illustration, nested navigation and long reflowable chapters. */
internal fun epubFixture(
    file: File,
    title: String,
    version: Int = 3,
    withCover: Boolean = false,
    brokenCover: Boolean = false,
    paragraphCount: Int = 100,
    imageLinked: Boolean = false,
    wideImage: Boolean = false,
): File {
    val image = ByteArrayOutputStream().use { output ->
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        bitmap.recycle()
        output.toByteArray()
    }
    val chapters = (1..2).associate { index ->
        val paragraphs = (1..paragraphCount).joinToString("") { number ->
            "<p id=\"p$number\">第 $index 节，第 $number 段。图文混排与阅读位置验收。" +
                "这是用于验证字号变化和翻页后续读的正文。".repeat(8) + "</p>"
        }
        "OEBPS/ch$index.xhtml" to (
            """
            <html xmlns="http://www.w3.org/1999/xhtml"><head><title>正文 $index</title>
            <link href="style.css" rel="stylesheet" type="text/css"/></head>
            <body><h1>正文 $index</h1>${if (imageLinked) "<a href='ch2.xhtml'>" else ""}<img src="picture.png" alt="验收插图"/>${if (imageLinked) "</a>" else ""}$paragraphs</body></html>
            """.trimIndent().toByteArray()
            )
    }
    val imageWidth = if (wideImage) "100%" else "100px"
    val entries = linkedMapOf(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
        """.trimIndent().toByteArray(),
        "OEBPS/content.opf" to """
            <package xmlns="http://www.idpf.org/2007/opf" version="$version.0" unique-identifier="id">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier>
            <dc:title>$title</dc:title><dc:creator>EPUB 测试作者</dc:creator><dc:language>zh</dc:language>
            <meta property="dcterms:modified">2026-11-08T00:00:00Z</meta>
            ${if (withCover) "<meta name=\"cover\" content=\"img\"/>" else ""}</metadata>
            <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
            <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
            <item id="css" href="style.css" media-type="text/css"/>
            <item id="img" href="picture.png" media-type="image/png"
            ${if (withCover && version == 3) "properties=\"cover-image\"" else ""}/></manifest>
            <spine toc="ncx"><itemref idref="ch1"/><itemref idref="ch2"/></spine></package>
        """.trimIndent().toByteArray(),
        "OEBPS/nav.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
            <head><title>目录</title></head><body><nav epub:type="toc"><ol>
            <li><a href="ch1.xhtml">第一节</a><ol><li><a href="ch1.xhtml#p50">第一节中段</a></li></ol></li>
            <li><a href="ch2.xhtml#p50">第二节锚点</a></li></ol></nav></body></html>
        """.trimIndent().toByteArray(),
        "OEBPS/toc.ncx" to """
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1"><head/>
            <docTitle><text>$title</text></docTitle><navMap>
            <navPoint id="n1" playOrder="1"><navLabel><text>第一节</text></navLabel><content src="ch1.xhtml"/></navPoint>
            <navPoint id="n2" playOrder="2"><navLabel><text>第二节锚点</text></navLabel><content src="ch2.xhtml#p50"/></navPoint>
            </navMap></ncx>
        """.trimIndent().toByteArray(),
        "OEBPS/style.css" to "img { width: $imageWidth; height: 100px; } p { line-height: 1.5; }".toByteArray(),
        "OEBPS/picture.png" to if (brokenCover) "invalid image".toByteArray() else image,
    )
    entries.putAll(chapters)
    ZipOutputStream(file.outputStream()).use { zip ->
        entries.forEach { (path, data) ->
            val entry = ZipEntry(path)
            if (path == "mimetype") {
                entry.method = ZipEntry.STORED
                entry.size = data.size.toLong()
                entry.crc = CRC32().apply { update(data) }.value
            }
            zip.putNextEntry(entry)
            zip.write(data)
            zip.closeEntry()
        }
    }
    return file
}
