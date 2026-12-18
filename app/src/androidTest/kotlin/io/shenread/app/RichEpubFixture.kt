package io.shenread.app

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal fun richEpubFixture(file: File, title: String, paragraphCount: Int = 150): File {
    epubFixture(file, title)
    val entries = linkedMapOf<String, ByteArray>()
    ZipInputStream(file.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            entries[entry.name] = zip.readBytes()
        }
    }
    fun chapter(body: String) = (
        "<html xmlns='http://www.w3.org/1999/xhtml' " +
            "xmlns:epub='http://www.idpf.org/2007/ops'><head><title>富文本验收</title></head><body>" + body +
            "</body></html>"
        ).toByteArray()
    entries["OEBPS/ch1.xhtml"] = chapter(
        """
        <p id='reader'>主正文阅读位置
        <a id='standard' epub:type='noteref' href='ch2.xhtml#fn1'>跨章注释①</a>
        <a id='role-note' role='doc-noteref' href='#local'>本章注释②</a>
        <a id='missing' epub:type='noteref' href='ch2.xhtml#missing'>缺失注释③</a></p>
        <p><ruby id='ruby'>漢<rt>hàn</rt></ruby> 保留注音 H<sub>2</sub>O x<sup>2</sup></p>
        <table id='wide' style='min-width:1200px'><caption>完整表格</caption>
        <tr><th colspan='2'>合并列</th><th>标题</th></tr>
        <tr><td rowspan='2'>合并行</td><td>甲</td><td>最右侧数据</td></tr><tr><td>乙</td><td>丙</td></tr></table>
        <pre id='code'>  preserve    spaces                              long_code_line_abcdefghijklmnopqrstuvwxyz</pre>
        <div class='poem'><p>诗行第一行<br/>诗行第二行</p></div>
    """ + (1..paragraphCount).joinToString("") {
            "<p id='p" + it + "'>第" + it + "段阅读正文，为换页和横屏保留足够的正文内容。</p>"
        } +
            "<aside id='local' role='doc-footnote'><p>本章角色注释 <em>斜体</em></p></aside>",
    )
    entries["OEBPS/ch2.xhtml"] = chapter(
        """
        <aside id='fn1' epub:type='footnote'><p><b>跨章注释内容</b>
        <ruby>漢<rt>hàn</rt></ruby><sup>2</sup><a href='#fn2'>另一条注释</a>
        <a href='https://example.org/reference'>参考链接</a></p>
        <table><tr><th colspan='2'>注释表格</th></tr><tr><td>甲</td><td>乙</td></tr></table>
        <a href='#fn2'><img src='picture.png' width='100' height='100' alt='注释插图'/></a></aside>
        <aside id='fn2' role='doc-endnote'><p>第二条注释内容 <i>斜体</i></p></aside>
    """,
    )
    ZipOutputStream(file.outputStream()).use { zip ->
        entries.forEach { (path, bytes) ->
            zip.putNextEntry(ZipEntry(path))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return file
}
