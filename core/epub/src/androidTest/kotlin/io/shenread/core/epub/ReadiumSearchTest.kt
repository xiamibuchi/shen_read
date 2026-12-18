@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.model.book.BookSearchQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.readium.r2.shared.util.use as useReadium

/** Exercises the actual Readium 3.4.0 parser, not an imitation of EPUB extraction. */
@RunWith(AndroidJUnit4::class)
class ReadiumSearchTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun chineseSubstringAcrossInlineTagsAndCaseSensitiveLiteralSearch() = runBlocking {
        withBook("<p>前文山<span>海</span>经后文 Ab.C ab.C AB.C AbxC</p>") { session ->
            assertTrue(session.searchable)
            val chinese = session.search(BookSearchQuery("山海")).last()
            assertNull(chinese.error)
            assertTrue(chinese.finished)
            val hit = chinese.hits.single()
            assertEquals("山海", hit.excerpt.substring(hit.matchStart, hit.matchEnd))
            assertEquals("epub-v1", hit.locator.resource)
            assertFalse(hit.locator.epub!!.cssSelector.isNullOrBlank())
            assertEquals(3, session.search(BookSearchQuery("Ab.C")).last().hits.size)
            assertEquals(1, session.search(BookSearchQuery("Ab.C", matchCase = true)).last().hits.size)
        }
    }

    @Test fun resourceFilterNeverMatchesAcrossChaptersAndBlockBoundariesAreExplicit() = runBlocking {
        withBook("<p>山海</p><p>经文</p><p>第一章专属</p>", "<p>山海经文</p><p>第二章专属</p>") { session ->
            val current = session.search(BookSearchQuery("专属", chapterIndex = 1)).last()
            assertEquals(1, current.totalChapters)
            assertEquals(1, current.scannedChapters)
            assertEquals(1, current.hits.single().locator.chapterIndex)
            assertTrue(session.search(BookSearchQuery("第一章", chapterIndex = 1)).last().hits.isEmpty())
            assertEquals(1, session.search(BookSearchQuery("山海\n经文", chapterIndex = 0)).last().hits.size)
            assertTrue(session.search(BookSearchQuery("山海经文", chapterIndex = 0)).last().hits.isEmpty())
            assertTrue(session.search(BookSearchQuery("专属\n山海")).last().hits.isEmpty())
        }
    }

    @Test fun emitsPartialBatchesStopsAtFiveHundredAndBoundsChineseNoWhitespaceExcerpts() = runBlocking {
        val content = (0..520).joinToString("") { "<p id='p$it'>编号${it}山海${"甲".repeat(100)}</p>" }
        withBook(content, "<p>山海不应继续扫描</p>") { session ->
            val events = session.search(BookSearchQuery("山海")).toList()
            val final = events.last()
            assertNull(final.error)
            assertTrue(final.finished)
            assertTrue(final.limited)
            assertEquals(500, final.hits.size)
            assertEquals(1, final.scannedChapters)
            assertTrue(events.any { !it.finished && it.hits.size == 25 })
            assertTrue(events.any { !it.finished && it.hits.size == 1 && it.scannedChapters == 0 })
            assertTrue(final.hits.all { it.excerpt.length <= 98 })
            assertEquals(500, final.hits.map { it.id }.distinct().size)
            assertTrue(final.hits.all { it.locator.chapterIndex == 0 })
        }
    }

    @Test fun continuationFindsAllMatchesAcrossResourcesAndRejectsChangedSearchConditions() = runBlocking {
        val firstChapter = (0 until 700).joinToString("") { "<p id='a" + it + "'>序号" + it + "目标句</p>" }
        val secondChapter = (0 until 403).joinToString("") { "<p id='b" + it + "'>序号" + it + "目标句</p>" }
        withBook(firstChapter, secondChapter) { session ->
            val first = session.search(BookSearchQuery("目标句")).last()
            val second = session.search(BookSearchQuery("目标句", continuation = first.nextCursor)).last()
            val third = session.search(BookSearchQuery("目标句", continuation = second.nextCursor)).last()
            listOf(first, second, third).forEach { assertNull(it.error) }
            assertEquals(listOf(500, 500, 103), listOf(first.hits.size, second.hits.size, third.hits.size))
            assertEquals(1103, (first.hits + second.hits + third.hits).map { it.id }.distinct().size)
            assertEquals(1, third.hits.first().locator.chapterIndex)
            assertNull(third.nextCursor)
            assertFalse(third.limited)
            assertNotNull(session.search(BookSearchQuery("其他", continuation = first.nextCursor)).last().error)
        }
    }

    @Test fun cancelledCollectionDoesNotClosePublicationAndNextSearchStillWorks() = runBlocking {
        val content = (0..200).joinToString("") { "<p>编号${it}山海经</p>" }
        withBook(content) { session ->
            val partial = session.search(BookSearchQuery("山海")).filter { it.hits.size >= 25 }.first()
            assertFalse(partial.finished)
            val second = session.search(BookSearchQuery("山海")).last()
            assertNull(second.error)
            assertTrue(second.finished)
            assertEquals(201, second.hits.size)
        }
    }

    @Test fun invalidQueriesHaveExplicitErrorsWithoutSearching() = runBlocking {
        withBook("<p>山海经</p>") { session ->
            listOf(BookSearchQuery(), BookSearchQuery("甲".repeat(129)), BookSearchQuery("山", chapterIndex = 4))
                .forEach { query ->
                    val result = session.search(query).last()
                    assertTrue(result.finished)
                    assertNotNull(result.error)
                    assertEquals(0, result.scannedChapters)
                }
        }
    }

    @Test fun chunkedPublicationKeepsOriginalChapterCountAndSearchCoordinates() = runBlocking {
        val chapter = (1..2400).joinToString("") {
            "<p>第 " + it + " 段，" + "这是用来验证大章节分块的正文。".repeat(12) + "</p>"
        }
        withBook(chapter, "<p>第二章</p>") { session ->
            val reader = session as ReadiumSession
            assertEquals(2, session.metadata.readingOrder.size)
            assertTrue(reader.renderOrder.size in 10..500)
            assertTrue(session.metadata.readingOrder.none { "_shenread_part=" in it.href })
            val result = session.search(BookSearchQuery("第 2399 段，")).last()
            assertNull(result.error)
            assertEquals(2, result.totalChapters)
            val target = requireNotNull(result.hits.single().locator.epub)
            assertEquals("OPS/c0.xhtml", target.href)
            assertEquals("body>p:nth-of-type(2399)", target.cssSelector)
            val rendered = reader.renderLocation(target)
            assertTrue(rendered.href.contains("_shenread_part="))
            assertEquals(target.cssSelector, reader.originalLocation(rendered).cssSelector)
            val url = requireNotNull(org.readium.r2.shared.util.Url(rendered.href))
            val resource = requireNotNull(reader.publication.get(url))
            val bytes = try {
                resource.read().getOrNull()!!
            } finally {
                resource.close()
            }
            assertTrue(bytes.size < 256 * 1024)
            val document = org.jsoup.Jsoup.parse(bytes.toString(Charsets.UTF_8))
            assertTrue(document.selectFirst(requireNotNull(rendered.cssSelector))!!.text().startsWith("第 2399 段"))
        }
    }

    @Test fun metadataOnlyOpenDoesNotPrepareReadingChunks() = runBlocking {
        val chapter = (1..2400).joinToString("") { "<p>正文" + "大章节内容".repeat(40) + "</p>" }
        withBook(chapter, prepareReading = false) { session ->
            val reader = session as ReadiumSession
            assertFalse(reader.chunksActive())
            assertEquals(1, reader.metadata.readingOrder.size)
            assertEquals(1, reader.renderOrder.size)
        }
    }

    @Test fun preparedSearchDoesNotRequestTheOriginalChapterResource() = runBlocking {
        val chapter = (1..2400).joinToString("") { "<p>第 $it 段，" + "正文".repeat(50) + "</p>" }
        withBook(chapter, prepareReading = false) { session ->
            val reader = session as ReadiumSession
            val folder = File(context.cacheDir, "prepared-search-" + java.util.UUID.randomUUID()).apply { mkdirs() }
            try {
                val index = requireNotNull(
                    EpubChunkDocument(folder, "part", {}).split(
                        java.io.StringReader("<html><body>$chapter</body></html>"),
                        "OPS/c0.xhtml",
                    ),
                )
                val denied = org.readium.r2.shared.publication.Publication(
                    reader.publication.manifest,
                    object : org.readium.r2.shared.util.data.Container<org.readium.r2.shared.util.resource.Resource> {
                        override val entries = emptySet<org.readium.r2.shared.util.Url>()
                        override fun get(
                            url: org.readium.r2.shared.util.Url,
                        ): org.readium.r2.shared.util.resource.Resource? = error("分块搜索不得请求原章节：$url")
                        override fun close() = Unit
                    },
                )
                denied.useReadium {
                    val search = ReadiumTextSearch(denied, session.metadata, preparedResource = { index })
                    val result = search.search(BookSearchQuery("第 2399 段，")).last()
                    assertNull(result.error)
                    assertEquals("body>p:nth-of-type(2399)", result.hits.single().locator.epub?.cssSelector)
                    val boundary = index.parts.first().last
                    val crossQuery = "正文\n第 " + (boundary + 1) + " 段，"
                    val cross = search.search(BookSearchQuery(crossQuery)).last().hits.single()
                    assertEquals(crossQuery, cross.locator.quote)
                    assertEquals(crossQuery.length, cross.matchEnd - cross.matchStart)
                    assertEquals("正文", cross.locator.epub?.highlight)
                    assertEquals(index.nodes[boundary].selector, cross.locator.epub?.cssSelector)
                    File(folder, index.parts.first().fileName).delete()
                    assertNotNull(search.search(BookSearchQuery("第 2399 段，")).last().error)
                }
            } finally {
                folder.deleteRecursively()
            }
        }
    }

    @Test fun chunkedSearchContinuationRetainsOriginalChapterAndDistinctRepeatedHits() = runBlocking {
        val chapter = (1..1200).joinToString("") {
            "<p id='p$it'>目标第 $it 段，" + "续搜正文".repeat(50) + "</p>"
        }
        withBook(chapter) { session ->
            assertTrue((session as ReadiumSession).chunksActive())
            val query = BookSearchQuery("目标")
            val first = session.search(query).last()
            val second = session.search(query.copy(continuation = requireNotNull(first.nextCursor))).last()
            val third = session.search(query.copy(continuation = requireNotNull(second.nextCursor))).last()
            assertEquals(listOf(500, 500, 200), listOf(first, second, third).map { it.hits.size })
            assertEquals(1200, (first.hits + second.hits + third.hits).map { it.id }.toSet().size)
            assertTrue(
                (first.hits + second.hits + third.hits).all {
                    it.locator.chapterIndex == 0 && it.locator.epub?.href == "OPS/c0.xhtml"
                },
            )
            assertNull(third.error)
            assertNull(third.nextCursor)
        }
    }

    private suspend fun withBook(
        vararg chapters: String,
        prepareReading: Boolean = true,
        block: suspend (EpubSession) -> Unit,
    ) {
        val file = createBook(chapters.toList())
        try {
            withTimeout(30_000) {
                val session =
                    withContext(Dispatchers.IO) { EpubEngines.create(context).open(file.path, prepareReading) }
                session.use { block(it) }
            }
        } finally {
            file.delete()
        }
    }

    private fun createBook(chapters: List<String>): File {
        val file = File.createTempFile("readium-search-", ".epub", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry("mimetype", "application/epub+zip")
            entry(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
                """.trimIndent(),
            )
            val manifest = chapters.indices.joinToString("") {
                "<item id='c$it' href='c$it.xhtml' media-type='application/xhtml+xml'/>"
            }
            val spine = chapters.indices.joinToString("") { "<itemref idref='c$it'/>" }
            entry(
                "OPS/book.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="book-id">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="book-id">search-fixture</dc:identifier>
                <dc:title>搜索测试</dc:title><dc:language>zh</dc:language></metadata>
                <manifest>$manifest</manifest><spine>$spine</spine></package>
                """.trimIndent(),
            )
            chapters.forEachIndexed { index, body ->
                entry(
                    "OPS/c$index.xhtml",
                    """<?xml version="1.0" encoding="UTF-8"?>
                    <html xmlns="http://www.w3.org/1999/xhtml"><head><title>第 ${index + 1} 章</title></head>
                    <body>$body</body></html>
                    """.trimIndent(),
                )
            }
        }
        return file
    }
}
