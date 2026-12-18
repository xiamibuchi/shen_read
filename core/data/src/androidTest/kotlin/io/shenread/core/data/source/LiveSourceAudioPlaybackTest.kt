package io.shenread.core.data.source

import android.os.Bundle
import android.util.Base64
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicitly enabled online test: original source rules through real Media3 decoding, with muted output. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LiveSourceAudioPlaybackTest {
    @Test
    fun sourceSearchTocAndAudioDecode() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val encoded = arguments.getString("audioSourceBase64")
        assumeTrue("Supply audioSourceBase64 to opt into live playback", !encoded.isNullOrBlank())
        val source = RoomBookSourceRepository.parseSourceDefinition(
            Base64.decode(checkNotNull(encoded), Base64.DEFAULT).toString(Charsets.UTF_8),
        )
        val context = instrumentation.targetContext
        val loader = WebContentLoader(context)
        val report = linkedMapOf<String, Any?>("source" to source.name)
        val network = OkHttpHostServices(NETWORK_TIMEOUT_SECONDS, WebViewRunner(context, loader), webContent = loader)
        val host = object : io.shenread.engine.js.HostServices by network {
            override suspend fun fetchWebContent(
                spec: io.shenread.engine.url.RequestSpec,
                script: String?,
                sourceRegex: String?,
            ) = network.fetchWebContent(spec, script, sourceRegex).also {
                report["webStatus"] = it.statusCode
                report["webAudioElements"] = org.jsoup.Jsoup.parse(it.body.orEmpty()).select("audio[src]").size
            }
        }
        val parser = RuleSourceParser(host)
        var player: ExoPlayer? = null
        try {
            val keyword = arguments.getString("audioKeyword") ?: "三体"
            val result = if (source.searchUrl.isNullOrBlank()) {
                report["entryMode"] = "explore"
                val kind = parser.exploreKinds(source).items.first { it.isLink && !it.url.isNullOrBlank() }
                parser.explore(source, checkNotNull(kind.url), 1)
            } else {
                report["entryMode"] = "search"
                parser.search(source, keyword, 1)
            }
            report["searchCount"] = result.size
            val bookIndex = arguments.getString("audioBookIndex")?.toIntOrNull() ?: 0
            val hit = checkNotNull(result.getOrNull(bookIndex)) { "Search returned no selected entry" }
            report["bookIndex"] = bookIndex
            report["title"] = hit.name
            val book = Book(
                BookId(hit.bookUrl), hit.name, hit.author, source.url, hit.coverUrl, hit.intro,
                0, 0, null, null, 0, type = BookType.AUDIO,
            )
            val toc = parser.toc(source, parser.tocPageUrl(source, hit.bookUrl) ?: hit.bookUrl, book)
            report["chapterCount"] = toc.size
            val chapterIndex = arguments.getString("audioChapterIndex")?.toIntOrNull() ?: 0
            val first =
                checkNotNull(toc.getOrNull(chapterIndex)?.takeUnless { it.isVolume || it.url.isNullOrBlank() }) {
                    "No playable chapter"
                }
            report["chapterIndex"] = chapterIndex
            report["chapterWebView"] = io.shenread.engine.url.UrlResolver(
                io.shenread.engine.SourceEngine(),
                source.url,
            ).resolve(checkNotNull(first.url)).useWebView
            val chapter = BookChapter(book.id, chapterIndex, first.title, url = first.url)
            val media = parser.contentWithContext(source, checkNotNull(first.url), book, chapter).body
            check(media is ChapterBody.Media) { "Content rule did not return audio" }
            // Do not print query strings, which some sources use for signed access tokens.
            report["audioHost"] = media.url.toHttpUrlOrNull()?.host
            val active = withContext(Dispatchers.Main) {
                ExoPlayer.Builder(context).setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        DefaultDataSource.Factory(
                            context,
                            SourceMediaHttp.factory().setDefaultRequestProperties(media.headers),
                        ),
                    ),
                ).build().also {
                    player = it
                    it.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                        override fun onLoadError(
                            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                            loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                            mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                            error: java.io.IOException,
                            wasCanceled: Boolean,
                        ) {
                            report["loadErrorType"] = error.javaClass.simpleName
                            report["loadErrorDataType"] = mediaLoadData.dataType
                        }

                        override fun onLoadCompleted(
                            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                            loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                            mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                        ) {
                            report["loadedBytes"] = (report["loadedBytes"] as? Long ?: 0L) + loadEventInfo.bytesLoaded
                        }
                    })
                    it.volume = 0f
                    it.setMediaSource(
                        SourceMediaHttp.mediaSource(
                            DefaultDataSource.Factory(
                                context,
                                SourceMediaHttp.factory().setDefaultRequestProperties(media.headers),
                            ),
                            MediaItem.fromUri(media.url),
                            audioOnly = true,
                        ),
                    )
                    it.prepare()
                    it.play()
                }
            }
            var firstPosition: Long? = null
            var firstPlayingTime: Long? = null
            withTimeout(PLAYBACK_TIMEOUT_MS) {
                while (true) {
                    val complete = withContext(Dispatchers.Main) {
                        active.playerError?.let { throw it }
                        val rendered = active.audioDecoderCounters?.renderedOutputBufferCount ?: 0
                        if (active.isPlaying && firstPosition == null) {
                            firstPosition = active.currentPosition
                            firstPlayingTime = android.os.SystemClock.elapsedRealtime()
                        }
                        val advanced = active.currentPosition - (firstPosition ?: active.currentPosition)
                        val elapsed = android.os.SystemClock.elapsedRealtime() -
                            (firstPlayingTime ?: android.os.SystemClock.elapsedRealtime())
                        report["positionMs"] = active.currentPosition
                        report["durationMs"] = active.duration
                        report["renderedAudioBuffers"] = rendered
                        report["renderedVideoBuffers"] = active.videoDecoderCounters?.renderedOutputBufferCount ?: 0
                        report["audioFormats"] =
                            active.currentTracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
                                .map { group ->
                                    (0 until group.length).map { index ->
                                        val format = group.getTrackFormat(index)
                                        listOf(
                                            format.sampleMimeType,
                                            format.codecs,
                                            format.sampleRate,
                                            format.channelCount,
                                            group.getTrackSupport(index),
                                            group.isTrackSelected(index),
                                            format.drmInitData?.schemeType,
                                        )
                                    }
                                }
                        report["advancedMs"] = advanced
                        val enoughPlayed = advanced >= REQUIRED_POSITION_MS && elapsed >= REQUIRED_POSITION_MS
                        active.isPlaying && rendered > 0 && enoughPlayed
                    }
                    if (complete) break
                    delay(POLL_MS)
                }
            }
            report["decodedPlayback"] = true
        } catch (error: Exception) {
            report["decodedPlayback"] = false
            report["errorType"] = error.javaClass.simpleName
            throw error
        } finally {
            withContext(Dispatchers.Main) { player?.release() }
            instrumentation.sendStatus(
                0,
                Bundle().apply { putString("stream", "AUDIO_PLAYBACK_RESULT=" + Gson().toJson(report) + "\n") },
            )
        }
    }

    private companion object {
        const val NETWORK_TIMEOUT_SECONDS = 15L
        const val PLAYBACK_TIMEOUT_MS = 45_000L
        const val REQUIRED_POSITION_MS = 2_000L
        const val POLL_MS = 200L
    }
}
