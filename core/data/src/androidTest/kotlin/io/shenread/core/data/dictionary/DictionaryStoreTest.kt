package io.shenread.core.data.dictionary

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class DictionaryStoreTest {
    @Test fun importAndDownloadShareAnEntryAndUpdateWithoutLosingLocalDictionaries() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val temporary = java.nio.file.Files.createTempDirectory(
            instrumentation.targetContext.cacheDir.toPath(),
            "dictionary-test-",
        ).toFile()
        try {
            val context = object : ContextWrapper(instrumentation.targetContext) {
                override fun getFilesDir(): File = temporary
            }
            fun fixture(name: String) = File(temporary, name).also { file ->
                instrumentation.context.assets.open("mdict/$name").use { input ->
                    file.outputStream().use(input::copyTo)
                }
            }
            val first = fixture("official-v1.mdx")
            val second = fixture("official-v2.mdx")
            val personal = fixture("personal.mdx")
            var version = 1
            var validDownload = true
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val body = when (request.url.pathSegments.last()) {
                    "index.json" -> catalog(first, second, version).encodeToByteArray()
                    "v1.mdx" -> first.readBytes()
                    else -> if (validDownload) second.readBytes() else first.readBytes()
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("OK").body(body.toResponseBody()).build()
            }.build()
            val store = DictionaryStore(context, client)
            val lookup = LocalDictionary(store)
            val emptyLibrary = lookup.lookup("book")
            assertTrue(!emptyLibrary.hasDictionaries && emptyLibrary.entries.isEmpty())

            store.import(Uri.fromFile(first))
            store.import(Uri.fromFile(first))
            val missingWord = lookup.lookup("missing word")
            assertTrue(missingWord.hasDictionaries && missingWord.entries.isEmpty())
            assertEquals(listOf("first"), lookup.lookup("alias").entries.single().senses)
            assertEquals(1, store.installed().size)

            val initial = store.offers(true).first { it.id == "en-zh" }
            assertEquals("en-zh", store.installed().single().id)
            val simultaneous = async { store.import(Uri.fromFile(personal)) }
            store.download(initial)
            simultaneous.await()
            assertEquals(setOf("first", "personal"), lookup.lookup("book").entries.flatMap { it.senses }.toSet())

            version = 2
            val update = store.offers(true).first { it.id == "en-zh" && it.version == 2 }
            validDownload = false
            val progress = mutableListOf<DictionaryDownloadProgress>()
            assertTrue(runCatching { store.download(update, progress::add) }.isFailure)
            assertTrue(DictionaryDownloadProgress.Installing !in progress)
            assertEquals(1, store.installed().first { it.id == "en-zh" }.version)
            validDownload = true
            progress.clear()
            store.download(update, progress::add)
            assertEquals(DictionaryDownloadProgress.Receiving(update.bytes), progress[progress.lastIndex - 1])
            assertEquals(DictionaryDownloadProgress.Installing, progress.last())
            assertEquals(2, store.import(Uri.fromFile(first)).version)
            store.import(Uri.fromFile(second))
            assertEquals(2, store.installed().size)
            assertEquals(setOf("second", "personal"), lookup.lookup("book").entries.flatMap { it.senses }.toSet())
            store.remove("en-zh")
            assertEquals(listOf("personal"), lookup.lookup("book").entries.single().senses)
        } finally {
            temporary.deleteRecursively()
        }
    }

    private fun catalog(first: File, second: File, version: Int): String {
        fun row(id: String, file: File, version: Int) = JSONObject()
            .put("id", id)
            .put("version", version)
            .put("bytes", file.length())
            .put("url", "https://example.test/v$version.mdx")
            .put(
                "sha256",
                MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
                    "%02x".format(it)
                },
            )
        val rows = JSONArray()
            .put(row("en-zh", first, 1))
            .put(row("zh-zh", first, 1).put("sha256", "1".repeat(64)))
            .put(row("zh-en", first, 1).put("sha256", "2".repeat(64)))
        if (version > 1) rows.put(row("en-zh", second, 2))
        return JSONObject().put("formatVersion", 1).put("dictionaries", rows).toString()
    }
}
