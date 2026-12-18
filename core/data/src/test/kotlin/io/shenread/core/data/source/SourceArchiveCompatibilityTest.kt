package io.shenread.core.data.source

import com.google.gson.Gson
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.js.JsRuntime
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SourceArchiveCompatibilityTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().use { bytes ->
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, value) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(value)
                zip.closeEntry()
            }
        }
        bytes.toByteArray()
    }
    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

    @Test fun pageAndRhinoReadTheSecondZipEntryAndExtractADirectory() {
        val archive = zip("a.txt" to "甲".toByteArray(), "b.bin" to byteArrayOf(0, -1, 65))
        val root = temporary.newFolder()
        val host = object : HostServices by HostServices.Empty {
            override fun pageFileRoot(sourceKey: String) = root.absolutePath
        }
        val page = SourcePageScripts(BookSource("https://zip.test", "压缩包"), null, host, null)
        fun call(method: String, vararg args: String) = page.call(method, Gson().toJson(args))
        try {
            assertEquals("[0,-1,65]", call("getZipByteArrayContent", archive.hex(), "b.bin"))
            assertEquals("甲", call("getZipStringContent", archive.hex(), "a.txt", "UTF-8"))
            assertEquals("null", call("getZipByteArrayContent", archive.hex(), "missing"))
            val path = call("downloadFile", archive.hex(), """https://zip.test/file,{"type":"zip"}""")
            val directory = call("unzipFile", path)
            assertTrue(directory.startsWith("/archives/extracted/"))
            assertEquals("甲", call("readTxtFile", "$directory/a.txt"))
            assertEquals("甲", call("run", "java.getZipStringContent('${archive.hex()}','a.txt','UTF-8')"))
            assertEquals("true", call("deleteFile", directory))
            assertFalse(root.resolve(directory.trimStart('/')).exists())
            assertTrue(root.resolve(path.trimStart('/')).isFile)
        } finally {
            page.close()
        }
    }

    @Test fun normalRuleBridgeAlsoReturnsDirectoryPathsAndDecodesHexDownloads() {
        val context = mockk<android.content.Context>()
        every { context.filesDir } returns temporary.newFolder()
        val host = OkHttpHostServices(2, appContext = context)
        val runtime = JsRuntime(host, true).apply { bind(cookieTag = "https://normal-zip.test") }
        val data = zip(
            "a.txt" to "正文".toByteArray(),
            "unicode.txt" to (byteArrayOf(-1, -2) + "自动编码".toByteArray(Charsets.UTF_16LE)),
        ).hex()
        assertEquals("正文", runtime.evalJsOrThrow("java.getZipStringContent('$data','a.txt','UTF-8')", null))
        assertEquals("自动编码", runtime.evalJsOrThrow("java.getZipStringContent('$data','unicode.txt')", null))
        val result = runtime.evalJsOrThrow(
            """
            var path=java.downloadFile('$data','https://normal-zip.test/file.zip');
            if(!java.getFile(path).exists()) throw 'missing file';
            var folder=java.unzipFile(path);
            java.readTxtFile(folder+'/a.txt');
            """.trimIndent(),
            null,
        )
        assertEquals("正文", result)
    }

    @Test fun traversalEntriesAreRejectedBeforeAnyFileCanBeExtracted() {
        val root = temporary.newFolder()
        val files = SourcePageFiles(root) { error("no network") }
        val path = files.save("/bad.zip", zip("../escape.txt" to "outside".toByteArray()))
        val archives = SourcePageArchives(files, kotlin.coroutines.EmptyCoroutineContext)
        assertThrows(IllegalArgumentException::class.java) { archives.unpack(path) }
        assertFalse(root.resolve("archives").exists())
        assertFalse(root.parentFile.resolve("escape.txt").exists())
    }
}
