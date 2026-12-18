package io.shenread.core.epub

import io.shenread.core.model.book.EpubLocation
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.StringReader

class EpubChunkDocumentTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun chunkedVerticalChaptersKeepRootStylesWithoutDuplicatingSdkStyleAttribute() {
        val paragraphs = (1..100).joinToString("") { "<p id='p$it'>第 $it 段，" + "竖排正文".repeat(20) + "</p>" }
        val source = "<html lang='ja' style='writing-mode:vertical-rl'><head><title>縦書き</title></head>" +
            "<body style='color:red'>$paragraphs</body></html>"
        val index = split(source, 1024)
        val documents = index.parts.map { Jsoup.parse(java.io.File(index.directory, it.fileName), "UTF-8") }
        assertTrue(documents.size > 1)
        assertTrue(
            documents.all {
                it.selectFirst("html")!!.attr(EPUB_ROOT_STYLE_ATTRIBUTE) ==
                    "writing-mode:vertical-rl"
            },
        )
        assertTrue(documents.all { !it.selectFirst("html")!!.hasAttr("style") })
        assertTrue(documents.all { it.body().attr("style") == "color:red" })
        assertEquals(Jsoup.parse(source).body().wholeText(), documents.joinToString("") { it.body().wholeText() })
        assertTrue(index.renderHrefs.all { it.startsWith("chapter.xhtml?") })
    }

    @Test fun longNestedChapterIsLosslessAndTailKeepsOriginalCoordinates() {
        val paragraphs = (1..12_000).joinToString("") { "<p>第 $it 段，<em>原文</em>与注音<ruby>字<rt>zi</rt></ruby>。</p>" }
        val source = "<html lang='zh'><head><link href='style.css' rel='stylesheet'/></head>" +
            "<body><section class='chapter'><div>前言 $paragraphs 后记</div></section></body></html>"
        val index = split(source)
        assertTrue(index.parts.size > 10)
        val documents = index.parts.map { Jsoup.parse(java.io.File(index.directory, it.fileName), "UTF-8") }
        val text = documents.joinToString("") { it.body().wholeText() }
        assertEquals(Jsoup.parse(source).body().wholeText(), text)
        assertEquals(12_000, documents.sumOf { it.select("ruby").size })
        assertTrue(documents.all { it.select("head link[href=style.css]").size == 1 })
        assertTrue(documents.maxOf { it.select("p").size } < 500)
        val target =
            EpubLocation(
                "chapter.xhtml",
                cssSelector = "body>section:nth-of-type(1)>div:nth-of-type(1)>p:nth-of-type(11990)",
            )
        val rendered = index.render(target)
        val part = index.renderHrefs.indexOf(rendered.href)
        assertTrue(part > 0)
        assertTrue(documents[part].selectFirst(requireNotNull(rendered.cssSelector))!!.text().startsWith("第 11990 段"))
        assertEquals(target.cssSelector, index.original(rendered, part).cssSelector)
        assertEquals("chapter.xhtml", index.original(rendered, part).href)
    }

    @Test fun tablesRubyListsAndFootnotesStayWholeAndRelativeLinksRemainUsable() {
        val before = (1..40).joinToString("") { "<p id='p$it'>" + "正文".repeat(20) + "</p>" }
        val table = "<table id='wide'><tr><th colspan='2'>标题</th></tr><tr><td>甲</td><td>乙</td></tr></table>"
        val note = "<aside id='note' epub:type='footnote'><p><em>注释</em><a href='#p1'>返回</a></p></aside>"
        val index = split("<body>$before$table<ol start='8'><li>第一项</li><li>第二项</li></ol>$note</body>", 1000)
        val documents = index.parts.map { Jsoup.parse(java.io.File(index.directory, it.fileName), "UTF-8") }
        assertEquals(1, documents.count { it.selectFirst("#wide") != null })
        assertEquals(2, documents.first { it.selectFirst("#wide") != null }.select("#wide tr").size)
        assertEquals(1, documents.count { it.selectFirst("ol[start=8] li:nth-child(2)") != null })
        val rendered = index.render(EpubLocation("chapter.xhtml", fragments = listOf("note")))
        val at = index.renderHrefs.indexOf(rendered.href)
        assertEquals("返回", documents[at].selectFirst("#note a[href='#p1']")!!.text())
        assertEquals("footnote", documents[at].selectFirst("#note")!!.attr("epub:type"))
    }

    @Test fun plainTextAndInterElementWhitespaceAreNotDropped() {
        val source = "<body>前文 <em>甲</em> <em>乙</em> 后文 " +
            (1..100).joinToString("") { "<div><span>段落 $it</span> 尾文</div>" } + "</body>"
        val index = split(source, 1024)
        val actual = index.parts.joinToString("") {
            Jsoup.parse(java.io.File(index.directory, it.fileName), "UTF-8").body().wholeText()
        }
        assertEquals(Jsoup.parse(source).body().wholeText(), actual)
    }

    @Test fun idsAndPrivateAttributesInOriginalInputCannotForgeNodeIdentity() {
        val source = "<body>" + (1..80).joinToString("") {
            "<p id='p$it' data-shenread-original-node='99999999'>第 $it 段 " + "正文".repeat(20) + "</p>"
        } + "</body>"
        val index = split(source, 1024)
        val location = EpubLocation("chapter.xhtml", cssSelector = "#p79")
        val render = index.render(location)
        assertEquals("#p79", render.cssSelector)
        assertEquals(location.cssSelector, index.original(render, index.renderHrefs.indexOf(render.href)).cssSelector)
    }

    @Test fun imageAndLongIdentifiedParagraphsMatchTheAndroidStressFixture() {
        val source = "<html><head><title>正文</title><link href='style.css' rel='stylesheet'/></head>" +
            "<body><h1>正文 1</h1><img src='picture.png' alt='图片'/>" + (1..12_000).joinToString("") {
                "<p id='p$it'>第 1 节，第 $it 段。图文混排与阅读位置验收。" +
                    "这是用于验证字号变化和翻页后续读的正文。".repeat(8) + "</p>"
            } + "</body></html>"
        val index = split(source)
        assertTrue(index.parts.size > 10)
        assertEquals(
            1,
            index.parts.sumOf {
                Jsoup.parse(java.io.File(index.directory, it.fileName), "UTF-8").select("img").size
            },
        )
    }

    @Test fun browserEscapesAndOriginalSiblingSelectorsNavigateToTheSameNode() {
        val source = "<body>" + (1..100).joinToString("") {
            "<p id='章:$it'>第 $it 段 " + "正文".repeat(30) + "</p>"
        } + "</body>"
        val index = split(source, 1024)
        val rendered = index.render(EpubLocation("chapter.xhtml", cssSelector = "#章\\:99"))
        val at = index.renderHrefs.indexOf(rendered.href)
        assertTrue(at > 0)
        val document = Jsoup.parse(java.io.File(index.directory, index.parts[at].fileName), "UTF-8")
        assertEquals("章:99", document.selectFirst(requireNotNull(rendered.cssSelector))!!.id())
    }

    @Test fun structuralStylesAreNotSilentlyChangedByChunking() {
        assertFalse(EpubChunkStyles.safeCss("p:nth-child(2n){color:red}"))
        assertFalse(EpubChunkStyles.safeCss("p + p {margin:0}"))
        assertFalse(EpubChunkStyles.safeCss("div {display:flex}"))
        assertTrue(EpubChunkStyles.safeCss("section > p {line-height:1.5} ruby rt {font-size:.5em}"))
    }

    @Test fun outputBudgetStopsPartialCachingBeforeItCanGrowWithoutBound() {
        val folder = temporary.newFolder()
        val document = "<body>" + (1..100).joinToString("") { "<p>正文段落 $it</p>" } + "</body>"
        val result = runCatching {
            EpubChunkDocument(folder, "part", {}, targetCharacters = 128, maxWrittenBytes = 1024)
                .split(StringReader(document), "chapter.xhtml")
        }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(folder.listFiles().orEmpty().sumOf { it.length() } <= 1024)
    }

    private fun split(html: String, target: Int = 32 * 1024): EpubChunkIndex = requireNotNull(
        EpubChunkDocument(temporary.newFolder(), "part", {}, target).split(StringReader(html), "chapter.xhtml"),
    )
}
