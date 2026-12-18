package io.shenread.core.data.source

import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.JsRuntime
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class SourceArchiveDeviceTest {
    @Test fun rarAndSolid7zWorkThroughPageAndNormalRuleBridges() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val host = OkHttpHostServices(2, appContext = context)
        for ((fixture, prefix) in listOf("pages.rar" to "Rar", "pages-solid.7z" to "7z")) {
            val hex = assets.open("archive-fixtures/$fixture").use {
                it.readBytes()
            }.joinToString("") { "%02x".format(it) }
            val source = BookSource("https://archive-${UUID.randomUUID()}.test", "解压验收")
            val page = SourcePageScripts(source, null, sourcePageHost(context, host), null)
            try {
                val bytes = page.call("get${prefix}ByteArrayContent", Gson().toJson(listOf(hex, "2.png")))
                assertTrue(bytes.startsWith("[-119,80,78,71,"))
                val file = page.call("downloadFile", Gson().toJson(listOf(hex, "https://archive.test/$fixture")))
                val folder = page.call("unArchiveFile", Gson().toJson(listOf(file)))
                assertTrue(folder.startsWith("/archives/extracted/"))
                assertTrue(page.call("readFile", Gson().toJson(listOf("$folder/2.png"))).startsWith("[-119,80,78,71,"))
                val runtime = JsRuntime(host, true).apply { bind(cookieTag = source.url) }
                assertEquals(
                    80,
                    (
                        runtime.evalJsOrThrow(
                            "java.get${prefix}ByteArrayContent('$hex','2.png')[1]",
                            null,
                        ) as Number
                        ).toInt(),
                )
            } finally {
                page.close()
            }
        }
    }

    @Test fun nativeLinkAndEncryptedArchivesFailBeforeExtraction() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        for ((name, messages) in listOf(
            "rar5-symlink.rar" to listOf("链接"),
            "pages-encrypted-header.7z" to listOf("加密", "密码"),
        )) {
            val root = File(context.cacheDir, "source-archive-${UUID.randomUUID()}")
            val files = SourcePageFiles(root) { error("no network") }
            val path = files.save("/data.bin", assets.open("archive-fixtures/$name").use { it.readBytes() })
            val error =
                assertThrows(Exception::class.java) {
                    SourcePageArchives(files, kotlin.coroutines.EmptyCoroutineContext).unpack(path)
                }
            assertTrue(error.toString(), messages.any { error.toString().contains(it) })
            assertFalse(root.resolve("archives/extracted").exists())
        }
    }
}
