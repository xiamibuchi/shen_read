@file:Suppress("MagicNumber")

package io.shenread.core.epub

import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.readium.r2.shared.publication.services.positionsByReadingOrder
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Invoke twice with cachePhase=seed/read: Android actually terminates the instrumentation process. */
class EpubPersistentProcessTest {
    @Test fun cacheSurvivesProcessRestartAndMatchesFreshReadiumCoordinates() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("cachePhase")
        assumeTrue(phase == "seed" || phase == "read")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.filesDir, "persistent-reading-probe.epub")
        val state = File(context.filesDir, "persistent-reading-probe-state.txt")
        val root = File(context.noBackupFilesDir, "epub-reading-cache")
        val before = root.listFiles().orEmpty().map(File::getName).toSet()
        if (phase == "seed") createBook(file)
        val revision = sha256(file.readBytes())
        val events = java.util.concurrent.CopyOnWriteArrayList<Perf.Event>()
        Perf.sink = events::add
        try {
            val cached =
                withContext(Dispatchers.IO) {
                    EpubEngines.create(context).open(file.path, revision = revision) as ReadiumSession
                }
            cached.use {
                assertTrue(it.chunksActive())
                if (phase == "seed") {
                    withTimeout(10_000) {
                        while (events.none { e -> e.name == "epub.reading-cache.written" }) delay(25)
                    }
                    assertTrue(events.any { e -> e.name == "epub.reading-cache.written" })
                    val created = root.listFiles().orEmpty().filter { f ->
                        f.name !in before &&
                            f.name.endsWith(".cache")
                    }
                    assertEquals(1, created.size)
                    state.writeText("${Process.myPid()}\n${created.single().name}")
                } else {
                    assertNotEquals(state.readLines().first().toInt(), Process.myPid())
                    assertTrue(events.any { e -> e.name == "epub.reading-cache.disk.hit" })
                    assertTrue(events.any { e -> e.name == "epub.chunks.plan.hit" })
                    assertFalse(
                        events.any { e ->
                            e.name == "epub.positions.compute" ||
                                e.name == "epub.reading-cache.memory.hit"
                        },
                    )
                    Perf.sink = null
                    val fresh =
                        withContext(Dispatchers.IO) { EpubEngines.create(context).open(file.path) as ReadiumSession }
                    fresh.use { baseline ->
                        assertEquals(baseline.metadata, it.metadata)
                        assertEquals(baseline.renderOrder, it.renderOrder)
                        assertEquals(
                            baseline.publication.positionsByReadingOrder(),
                            it.publication.positionsByReadingOrder(),
                        )
                    }
                }
            }
        } finally {
            Perf.sink = null
            if (phase == "read") {
                state.takeIf(File::isFile)?.readLines()?.getOrNull(1)?.takeIf {
                    it.matches(Regex("[a-f0-9]{64}-[a-f0-9]{64}\\.cache"))
                }
                    ?.let { File(root, it).delete() }
                file.delete()
                state.delete()
            }
        }
    }

    private fun createBook(file: File) = ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        entry("mimetype", "application/epub+zip")
        entry(
            "META-INF/container.xml",
            """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
        )
        entry(
            "OPS/book.opf",
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">${UUID.randomUUID()}</dc:identifier><dc:title>持久缓存测试</dc:title><dc:language>zh</dc:language></metadata><manifest><item id="a" href="a.xhtml" media-type="application/xhtml+xml"/><item id="b" href="b.xhtml" media-type="application/xhtml+xml"/><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/></manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""",
        )
        entry(
            "OPS/a.xhtml",
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>长章节</title></head><body>""" +
                (1..800).joinToString("") { "<p id='p$it'>第 $it 段，" + "正文缓存检验。".repeat(100) + "</p>" } +
                "</body></html>",
        )
        entry(
            "OPS/b.xhtml",
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>后章</title></head><body><p id="last">末章正文</p></body></html>""",
        )
        entry(
            "OPS/nav.xhtml",
            """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol><li><a href="a.xhtml#p10">长章节</a></li><li><a href="b.xhtml#last">后章</a></li></ol></nav></body></html>""",
        )
    }
}
