package io.shenread.app

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Independent author-style expectations; deliberately not built from reader CSS. */
internal fun epubLayoutAuditFixture(file: File, kind: String, fontSource: File): File {
    val vertical = kind == "japanese" || kind == "classical"
    val text = when (kind) {
        "classical" -> "子曰：「學而時習之，不亦說乎？有朋自遠方來，不亦樂乎？人不知而不慍，不亦君子乎？」"
        else -> "山の向こうで、小さな鈴が鳴った。「今日は、どこへ行こうか。」彼女は空を見上げた。"
    }
    val paragraphs = (1..70).joinToString("") { "<p id='p$it'>第${it}段。${text.repeat(3)}</p>" }
    val features = when (kind) {
        "normal", "mixed" -> """
            <h1>普通正文回归基准</h1>
            <p id='normal'>普通小说正文，中文标点：逗号、句号。English words, punctuation and 12345.</p>
            <p id='baseline-second'>第二段正文，检查首行缩进、段间距与连续文字。${text.repeat(3)}</p>
        """

        "horizontal" -> """
            <p id='centered' style='text-align:center;text-indent:0'><img id='center-image' src='art.svg'
              style='width:90px;height:120px' alt='居中插图'/></p>
            <p id='normal'>普通正文 —</p>
            <p id='dialogue'>「<span id='large' style='font-size:1.6em'>大きな声！</span>」
            <span id='small' style='font-size:.7em'>小声の返事。</span></p>
            <p><span id='colored' style='color:#b40000'>赤い手紙</span>
            <span id='embedded' style='font-family:foobar'>——</span></p>
            <div id='float-group'><img id='float-image' src='art.svg'
              style='float:left;width:28%;height:auto;margin:0 1em 1em 0' alt='环绕插图'/>
            <p id='wrap-text'>${text.repeat(8)}</p></div>
        """

        "japanese" ->
            """
            <p id='normal'><ruby id='ruby'>空<rt id='rt'>そら</rt></ruby>を見た。
            <span id='emphasis' style='text-emphasis:filled sesame red;-webkit-text-emphasis:filled sesame red'>秘密の約束</span>
            第<span id='tcy' style='text-combine-upright:all;-webkit-text-combine:horizontal'>12</span>章。</p>
            <p>「<span id='large' style='font-size:1.6em'>待って！</span>」
            <span id='small' style='font-size:.7em'>遠くの声。</span></p>
            <p><span id='colored' style='color:#b40000'>赤い文字</span>
            <span id='embedded' style='font-family:foobar'>——</span></p>
        """

        "classical" ->
            """
            <h2>論語・學而第一</h2><p id='normal'>子曰：<ruby id='ruby'>說<rt id='rt'>悅也</rt></ruby>。
            <span id='small' style='font-size:.6em'>朱注：學之為言效也。</span>
            <span id='emphasis' style='text-emphasis:filled dot'>學而時習之</span>。</p>
            <p id='colored' style='color:#b40000'>朱批：時習則所學者在我。</p>
        """

        "fullpage" ->
            """
            <figure id='plate' style='margin:0;break-after:page;text-align:center'>
            <img id='full-image' src='art.svg' style='width:100%;height:auto' alt='整页插图：上、中、下标记'/>
            <figcaption id='caption'>整页插图末端</figcaption></figure><p id='normal'>插图后的正文。</p>
        """

        else -> error("Unknown fixture: $kind")
    }
    val entries = linkedMapOf(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """
            <container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'><rootfiles>
            <rootfile full-path='OPS/book.opf' media-type='application/oebps-package+xml'/></rootfiles></container>
        """.trimIndent().toByteArray(),
        "OPS/book.opf" to """
            <package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='id'><metadata
            xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>layout-audit-$kind</dc:identifier>
            <dc:title>排版验收-$kind</dc:title><dc:creator>ShenRead independent test fixture</dc:creator>
            <dc:language>${if (kind == "classical") "zh-Hant" else "ja"}</dc:language>
            <meta property='dcterms:modified'>2026-12-01T00:00:00Z</meta></metadata><manifest>
            <item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/>
            <item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>
            <item id='css' href='style.css' media-type='text/css'/>
            <item id='art' href='art.svg' media-type='image/svg+xml'/>
            <item id='font' href='foobar.ttf' media-type='font/ttf'/></manifest>
            <spine page-progression-direction='${if (vertical) "rtl" else "ltr"}'>
            <itemref idref='chapter'/></spine></package>
        """.trimIndent().toByteArray(),
        "OPS/nav.xhtml" to """
            <html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops'>
            <head><title>目录</title></head><body><nav epub:type='toc'><ol>
            <li><a href='chapter.xhtml'>排版验收</a></li></ol></nav></body></html>
        """.trimIndent().toByteArray(),
        "OPS/chapter.xhtml" to """
            <html xmlns='http://www.w3.org/1999/xhtml' lang='${if (kind == "classical") "zh-Hant" else "ja"}'>
            <head><title>$kind</title><link rel='stylesheet' type='text/css' href='style.css'/></head>
            <body>$features$paragraphs<p id='end'>本章结束。終わり。</p></body></html>
        """.trimIndent().toByteArray(),
        "OPS/style.css" to """
            @font-face{font-family:foobar;src:url(foobar.ttf)}
            html,body{writing-mode:${if (vertical) "vertical-rl" else "horizontal-tb"};}
            body{font-family:serif;font-size:18px;line-height:1.8;margin:0;}
            p{margin:0 0 1em;}rt{font-size:50%;}#float-group{display:flow-root;}
        """.trimIndent().toByteArray(),
        "OPS/art.svg" to """
            <svg xmlns='http://www.w3.org/2000/svg' width='800' height='1200' viewBox='0 0 800 1200'>
            <rect width='800' height='1200' fill='#d9e7ed'/><circle cx='400' cy='420' r='220' fill='#8ca69a'/>
            <path d='M0 850 L400 550 L800 850 V1200 H0Z' fill='#6d7b8d'/>
            <g font-size='70' text-anchor='middle' fill='#142b38'><text x='400' y='100'>TOP</text>
            <text x='400' y='640'>MIDDLE</text><text x='400' y='1130'>BOTTOM</text></g></svg>
        """.trimIndent().toByteArray(),
    )
    if (kind == "mixed") {
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").toString(Charsets.UTF_8)
            .replace(
                "</manifest>",
                "<item id='vertical' href='vertical.xhtml' media-type='application/xhtml+xml'/>" +
                    "<item id='tail' href='tail.xhtml' media-type='application/xhtml+xml'/></manifest>",
            )
            .replace("</spine>", "<itemref idref='vertical'/><itemref idref='tail'/></spine>").toByteArray()
        entries["OPS/vertical.xhtml"] = """
            <html xmlns='http://www.w3.org/1999/xhtml' lang='ja' style='writing-mode:vertical-rl'>
            <head><title>竖排章节</title><link rel='stylesheet' href='style.css' type='text/css'/></head>
            <body style='writing-mode:vertical-rl'><p id='normal'>竖排章节开始。</p>$paragraphs<p id='end'>竖排章节结束。</p></body></html>
        """.trimIndent().toByteArray()
        entries["OPS/tail.xhtml"] = entries.getValue("OPS/chapter.xhtml")
    }
    ZipFile(fontSource).use { zip ->
        entries["OPS/foobar.ttf"] =
            zip.getInputStream(zip.getEntry("OPS/fonts/foobar.ttf")).readBytes()
    }
    ZipOutputStream(file.outputStream()).use { zip ->
        entries.forEach { (path, bytes) ->
            zip.putNextEntry(
                ZipEntry(path).apply {
                    if (path == "mimetype") {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        crc = CRC32().apply { update(bytes) }.value
                    }
                },
            )
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return file
}
