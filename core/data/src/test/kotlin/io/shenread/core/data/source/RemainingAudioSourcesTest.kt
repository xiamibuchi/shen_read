package io.shenread.core.data.source

import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.SearchResult
import io.shenread.engine.SourceEngine
import io.shenread.engine.js.JsRuntime
import io.shenread.engine.url.UrlResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Opt-in public-source diagnostics. Sample failures are never presented as proof the entire site is broken. */
class RemainingAudioSourcesTest {
    @Test
    fun inspectOriginalAudioSourcesAndFreeMediaSamples() = runBlocking {
        val input = System.getenv("REMAINING_AUDIO_INPUT")
        assumeTrue("Set REMAINING_AUDIO_INPUT to the original audio subset", !input.isNullOrBlank())
        val directory = File(checkNotNull(System.getenv("REMAINING_AUDIO_OUTPUT"))).apply { mkdirs() }
        val sources = JsonParser.parseString(File(checkNotNull(input)).readText()).asJsonArray.map {
            RoomBookSourceRepository.parseSourceDefinition(it.toString())
        }
        val semaphore = Semaphore(PARALLELISM)
        val results = sources.map { source ->
            async(Dispatchers.IO) {
                val evidence = linkedMapOf<String, Any?>("name" to source.name, "source" to source.url)
                try {
                    semaphore.withPermit { withTimeout(SOURCE_TIMEOUT_MS) { inspect(source, directory, evidence) } }
                } catch (error: Exception) {
                    evidence["error"] = error.message?.lineSequence()?.firstOrNull()
                    evidence["errorType"] = error.javaClass.simpleName
                }
                synchronized(directory) {
                    File(directory, "results.jsonl").appendText(GsonBuilder().create().toJson(evidence) + "\n")
                }
                evidence
            }
        }.awaitAll()
        File(directory, "results.json").writeText(GsonBuilder().setPrettyPrinting().create().toJson(results))
        println("Audio sample diagnostics finished: inspect mediaAccessible and per-sample evidence.")
    }

    private suspend fun inspect(source: BookSource, directory: File, evidence: MutableMap<String, Any?>) {
        val network = OkHttpHostServices(NETWORK_SECONDS)
        val host = SourceProbeTrace(network, source.url, File(directory, "requests.jsonl"))
        val parser = RuleSourceParser(host).apply { strictJs = true }
        val attempts = mutableListOf<Map<String, Any?>>()
        val samples = mutableListOf<Map<String, Any?>>()
        evidence["searches"] = attempts
        evidence["samples"] = samples
        val keywords = listOfNotNull(source.ruleSearch?.checkKeyWord, "三体", "三国演义").distinct()
        if (source.searchUrl.isNullOrBlank()) {
            val kinds = parser.exploreKinds(source).items.filter { it.isLink && !it.url.isNullOrBlank() }
            evidence["exploreCategories"] = kinds.size
            for (kind in kinds.take(EXPLORE_LIMIT)) {
                val hits = parser.explore(source, checkNotNull(kind.url))
                if (inspectHits(source, parser, network, hits, kind.title, samples, evidence)) return
            }
        } else {
            for (keyword in keywords.take(KEYWORD_LIMIT)) {
                val hits = parser.search(source, keyword, 1)
                attempts += mapOf("keyword" to keyword, "count" to hits.size)
                if (inspectHits(source, parser, network, hits, keyword, samples, evidence)) return
            }
        }
        evidence["mediaAccessible"] = false
    }

    private suspend fun inspectHits(
        source: BookSource,
        parser: RuleSourceParser,
        network: OkHttpHostServices,
        hits: List<SearchResult>,
        keyword: String,
        samples: MutableList<Map<String, Any?>>,
        evidence: MutableMap<String, Any?>,
    ): Boolean {
        for ((bookIndex, hit) in hits.take(BOOK_LIMIT).withIndex()) {
            val sample = linkedMapOf<String, Any?>("keyword" to keyword, "bookIndex" to bookIndex, "title" to hit.name)
            samples += sample
            try {
                val book = Book(
                    BookId(hit.bookUrl), hit.name, hit.author, source.url, hit.coverUrl, hit.intro,
                    0, 0, null, null, 0, type = BookType.AUDIO,
                )
                runCatching { parser.bookInfo(source, hit.bookUrl) }
                val tocUrl = parser.tocPageUrl(source, hit.bookUrl) ?: hit.bookUrl
                val chapters = parser.toc(source, tocUrl, book)
                sample["chapterCount"] = chapters.size
                val candidates = chapters.withIndex().filter {
                    !it.value.isVolume && !it.value.isVip && !it.value.isPay
                }
                for ((chapterIndex, first) in candidates.take(CHAPTER_LIMIT)) {
                    val url = first.url ?: continue
                    val chapter = BookChapter(book.id, chapterIndex, first.title, url = url)
                    val body = parser.contentWithContext(source, url, book, chapter).body
                    if (body is ChapterBody.Media && checkMedia(source, body, network, sample)) {
                        sample["chapterIndex"] = chapterIndex
                        evidence["mediaAccessible"] = true
                        evidence["selectedSample"] = sample
                        return true
                    }
                }
            } catch (error: Exception) {
                sample["error"] = error.message?.lineSequence()?.firstOrNull()
            }
        }
        return false
    }

    private suspend fun checkMedia(
        source: BookSource,
        body: ChapterBody.Media,
        network: OkHttpHostServices,
        sample: MutableMap<String, Any?>,
    ): Boolean {
        val runtime = JsRuntime(network, true).apply {
            bind(
                source = SourceScriptSupport.source(source, null),
                baseUrl = source.url,
                cookieTag = source.url.takeIf { source.enabledCookieJar },
            )
        }
        SourceScriptSupport.library(source, network, runtime)
        val headers = SourceScriptSupport.headers(source.header) { runtime.evalJsOrThrow(it, null) }
        val spec = UrlResolver(SourceEngine(runtime), source.url, source.url.takeIf { source.enabledCookieJar })
            .resolve(body.url)
        return network.openResponse(
            spec.copy(headers = headers + body.headers + spec.headers + ("Range" to "bytes=0-4095")),
        ).use {
            val bytes = it.body.byteStream().readNBytes(SAMPLE_BYTES)
            val type = it.header("Content-Type").orEmpty()
            sample["mediaStatus"] = it.code
            sample["mediaType"] = type
            sample["mediaBytes"] = bytes.size
            sample["mediaHost"] = it.request.url.host
            it.isSuccessful && (
                type.startsWith("audio/") || type.contains("mpegurl") ||
                    bytes.take(ID3_BYTES).toByteArray().toString(Charsets.US_ASCII) == "ID3"
                )
        }
    }

    private companion object {
        const val PARALLELISM = 4
        const val NETWORK_SECONDS = 10L
        const val SOURCE_TIMEOUT_MS = 120_000L
        const val KEYWORD_LIMIT = 3
        const val BOOK_LIMIT = 8
        const val CHAPTER_LIMIT = 3
        const val EXPLORE_LIMIT = 2
        const val SAMPLE_BYTES = 4096
        const val ID3_BYTES = 3
    }
}
