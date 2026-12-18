package io.shenread.core.data.dictionary

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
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
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class DictionaryStoreTest {
    @Test fun dictionarySourcesPreferMirrorAndReportFailureAfterGitHub() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val temporary = java.nio.file.Files.createTempDirectory(
            instrumentation.targetContext.cacheDir.toPath(),
            "dictionary-mirror-test-",
        ).toFile()
        try {
            val context = object : ContextWrapper(instrumentation.targetContext) {
                override fun getFilesDir(): File = temporary
            }
            val source = File(temporary, "fixture.mdx").also { file ->
                instrumentation.context.assets.open("mdict/official-v1.mdx").use { input ->
                    file.outputStream().use(input::copyTo)
                }
            }
            val githubIndex = catalog(source, source, 1)
            val mirrorIndex = JSONObject(githubIndex).apply {
                val rows = getJSONArray("dictionaries")
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    row.put("fallbackUrl", row.getString("url"))
                        .put("url", "https://mirror.test/dictionaries/v1.mdx")
                }
            }.toString()
            val requests = mutableListOf<String>()
            var mirrorCatalogOnline = false
            var mirrorFile: ByteArray? = source.readBytes()
            var githubOnline = true
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                requests += "${request.url.host}/${request.url.pathSegments.last()}"
                val (code, body) = when (requests.last()) {
                    "mirror.test/index.json" ->
                        if (mirrorCatalogOnline) 200 to mirrorIndex.encodeToByteArray() else 503 to ByteArray(0)

                    "github.com/index.json" ->
                        if (githubOnline) 200 to githubIndex.encodeToByteArray() else 502 to ByteArray(0)

                    "mirror.test/v1.mdx" -> mirrorFile?.let { 200 to it } ?: (503 to ByteArray(0))

                    "github.com/v1.mdx" ->
                        if (githubOnline) 200 to source.readBytes() else 502 to ByteArray(0)

                    else -> error("Unexpected request")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                    .message("Test response").body(body.toResponseBody()).build()
            }.build()
            val store = DictionaryStore(context, client, "https://mirror.test/dictionaries")
            val githubOffers = store.offers(true)
            val oldOffer = githubOffers.first { it.id == "en-zh" }
            assertEquals(listOf("mirror.test/index.json", "github.com/index.json"), requests)
            requests.clear()

            val installed = store.download(oldOffer)
            assertEquals(listOf("mirror.test/v1.mdx"), requests)
            requests.clear()

            mirrorFile = null
            githubOnline = false
            assertTrue(runCatching { store.offers(true) }.exceptionOrNull() is IOException)
            assertEquals(listOf("mirror.test/index.json", "github.com/index.json"), requests)
            assertEquals(githubOffers, store.offers(false))
            requests.clear()

            val progress = mutableListOf<DictionaryDownloadProgress>()
            assertTrue(runCatching { store.download(oldOffer, progress::add) }.exceptionOrNull() is IOException)
            assertEquals(listOf("mirror.test/v1.mdx", "github.com/v1.mdx"), requests)
            assertTrue(DictionaryDownloadProgress.Installing !in progress)
            assertEquals(installed, store.installed().single())
            val lookup = LocalDictionary(store)
            assertEquals(listOf("first"), lookup.lookup("book").entries.single().senses)
            requests.clear()

            mirrorCatalogOnline = true
            mirrorFile = ByteArray(source.length().toInt())
            githubOnline = true
            store.offers(true)
            store.download(oldOffer)
            assertEquals(listOf("mirror.test/index.json", "mirror.test/v1.mdx", "github.com/v1.mdx"), requests)
            assertEquals(listOf("first"), lookup.lookup("book").entries.single().senses)
        } finally {
            temporary.deleteRecursively()
        }
    }

    @Test fun cancelingARequestStopsBeforeTheFallback() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val requests = ConcurrentLinkedQueue<String>()
        val started = CompletableDeferred<Unit>()
        val canceled = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    canceled.countDown()
                }
            })
            .addInterceptor { chain ->
                requests.add(chain.request().url.host)
                started.complete(Unit)
                check(canceled.await(5, TimeUnit.SECONDS)) { "The active call was not canceled" }
                throw IOException("Canceled")
            }
            .build()
        val store = DictionaryStore(context, client, "https://mirror.test/dictionaries")
        val refresh = async { store.offers(true) }

        withTimeout(5_000) { started.await() }
        refresh.cancelAndJoin()

        assertEquals(listOf("mirror.test"), requests.toList())
    }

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
            .put("url", "https://github.com/xiamibuchi/shen_read/releases/download/dictionaries/v$version.mdx")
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
