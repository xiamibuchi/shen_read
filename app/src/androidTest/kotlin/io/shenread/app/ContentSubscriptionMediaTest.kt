@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.data.download.AdaptiveMediaDownloader
import io.shenread.core.data.download.DirectFileDownloader
import io.shenread.core.data.download.decodeStreamKeys
import io.shenread.core.data.repository.ContentStateJournal
import io.shenread.core.data.repository.ContentSubscriptionArchive
import io.shenread.core.data.repository.RoomContentSubscriptions
import io.shenread.core.data.source.*
import io.shenread.core.data.sync.WebDavAccountStore
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.source.*
import io.shenread.engine.js.HostServices
import io.shenread.feature.reader.SubscriptionReaderTools
import io.shenread.feature.reader.media.BookMediaService
import io.shenread.feature.source.subscription.SubscriptionsScreen
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltAndroidTest
class ContentSubscriptionMediaTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    @SpecialDeviceTest
    fun articleSpeechUsesTheExistingSystemDriverAndPersistsArticlePosition() = runBlocking {
        hilt.inject()
        val engine = InstrumentationRegistry.getArguments().getString("ttsEngine") ?: "io.shenread.feature.reader.test"
        val voice = if (engine == "io.shenread.feature.reader.test") "fixture.zh" else ""
        val engines = context.packageManager.queryIntentServices(
            android.content.Intent("android.intent.action.TTS_SERVICE"),
            0,
        )
        org.junit.Assume.assumeTrue(engines.any { it.serviceInfo.packageName == engine })
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        val previous = deps.readAloudSettings().settings.first()
        val source = "https://speech-article.test/" + UUID.randomUUID()
        try {
            deps.readAloudSettings().update(io.shenread.core.model.settings.ReadAloudSettings(engine, voice))
            deps.contents().import(
                org.json.JSONObject().apply {
                    put("sourceUrl", source)
                    put("sourceName", "文章朗读验收")
                    put("enabled", false)
                    put("singleUrl", true)
                    put("cacheFirst", true)
                    put("startHtml", "<p>" + "这是文章朗读流程，验证正文与阅读位置。".repeat(8) + "</p>")
                }.toString(),
            )
            val id = deps.contents().refresh(source).articles.single().id
            deps.contents().loadArticle(id)
            ActivityScenario.launch(MainActivity::class.java).use {
                io.shenread.feature.reader.aloud.ReadAloudService.start(context, "article:$id", 0, 0)
                withTimeout(60_000) {
                    while ((deps.contents().article(id)?.scrollFraction ?: 0f) <= 0f) {
                        val state = io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value
                        check(state.error == null) { state.error.orEmpty() }
                        delay(50)
                    }
                }
                assertTrue(deps.contents().article(id)!!.lastReadAt > 0)
            }
        } finally {
            io.shenread.feature.reader.aloud.ReadAloudService.stop(context)
            deps.readAloudSettings().update(previous)
            deps.contents().remove(source)
            deps.contents().deleteArticles(deps.contents().observeArticles(source).first().map { it.id })
        }
    }

    @Test fun pausedArticleFileResumesWithRangeAndKeepsTheSameDurableTask() = runBlocking {
        hilt.inject()
        val deps = EntryPointAccessors.fromApplication(context, AssetTestDependencies::class.java)
        AssetFixtureServer().use { server ->
            MediaWorkspace(context, deps.media()).use { w ->
                w.repo.import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", server.base)
                        put("sourceName", "续传验收")
                        put("singleUrl", true)
                        put("cacheFirst", true)
                        put("startHtml", "<video src='${server.base}/slow.bin'></video>")
                    }.toString(),
                )
                val id = w.repo.refresh(server.base).articles.single().id
                w.queue.enqueue(listOf(id), "FULL")
                val active = launch(Dispatchers.IO) { w.queue.run(id) }
                withTimeout(10_000) { while (w.queue.tasks.first().single().bytes == 0L) delay(20) }
                w.queue.pause(id)
                active.cancelAndJoin()
                assertEquals("PAUSED", w.queue.tasks.first().single().state)
                w.queue.resume(id)
                withTimeout(20_000) { w.queue.run(id) }
                assertEquals("COMPLETED", w.queue.tasks.first().single().state)
                assertTrue(server.ranges.isNotEmpty())
                assertEquals(server.payload.size.toLong(), w.assets.file(id, "${server.base}/slow.bin")!!.length())
            }
        }
    }

    @Test fun archivedScriptsStylesAndFramesRenderAfterTheirServerStops() = runBlocking {
        hilt.inject()
        val deps = EntryPointAccessors.fromApplication(context, AssetTestDependencies::class.java)
        val server = AssetFixtureServer(
            mapOf(
                "/style.css" to "@import 'extra.css';#article{font-size:23px}".toByteArray(),
                "/extra.css" to "#article{font-weight:600}".toByteArray(),
                "/script.js" to "window.offlineMarker='ready';".toByteArray(),
                "/frame.html" to "<html><body>离线子页面</body></html>".toByteArray(),
            ),
        )
        MediaWorkspace(context, deps.media()).use { w ->
            try {
                val body = "<link rel='stylesheet' href='/style.css'><p id='article'>离线网页</p>" +
                    "<script src='/script.js'></script><iframe src='/frame.html'></iframe>"
                w.repo.import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", server.base)
                        put("sourceName", "静态网页离线")
                        put("singleUrl", true)
                        put("cacheFirst", true)
                        put("startHtml", body)
                    }.toString(),
                )
                val id = w.repo.refresh(server.base).articles.single().id
                val article = w.repo.loadArticle(id)
                val result = w.assets.saveBundle(article, emptyMap(), "FULL")
                assertEquals("PARTIAL", result.first)
                assertNotNull(w.assets.file(id, "${server.base}/extra.css"))
                server.close()
                val views = ContentArticleWebViews(OkHttpHostServices(1), w.parser, offline = w.assets)
                val view =
                    withContext(Dispatchers.Main) {
                        views.create(context, article, w.repo.observeSources().first().single())
                    }
                try {
                    val ready = AtomicReference("")
                    val script = "Boolean(window.offlineMarker==='ready' && " +
                        "getComputedStyle(document.getElementById('article')).fontSize==='23px' && " +
                        "window.frames[0].document.body.innerText.indexOf('离线子页面')>=0)"
                    withTimeout(10_000) {
                        while (ready.get() != "true") {
                            withContext(Dispatchers.Main) { view.evaluateJavascript(script) { ready.set(it) } }
                            delay(50)
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { view.destroy() }
                }
            } finally {
                server.close()
            }
        }
    }

    @Test fun articleAdaptiveMediaPlaysOfflineAfterCompleteArchiveMovesToAnotherInstallation() = runBlocking {
        hilt.inject()
        val deps = EntryPointAccessors.fromApplication(context, AssetTestDependencies::class.java)
        for (path in listOf("hls/video.m3u8", "dash/audio.mpd")) {
            val server = AssetFixtureServer()
            val first = MediaWorkspace(context, deps.media())
            val second = MediaWorkspace(context, deps.media())
            try {
                val video = path.endsWith("m3u8")
                val tag = if (video) "video" else "audio"
                first.repo.import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", server.base)
                        put("sourceName", "离线媒体备份")
                        put("singleUrl", true)
                        put("cacheFirst", true)
                        put("startHtml", "<$tag controls src='${server.base}/$path'></$tag>")
                    }.toString(),
                )
                val id = first.repo.refresh(server.base).articles.single().id
                val article = first.repo.loadArticle(id)
                val result = withTimeout(30_000) { first.assets.saveBundle(article, emptyMap(), "FULL") }
                assertEquals("FULL", result.first)
                first.db.subscriptionDao().offline(id, result.first, result.second)
                val backup = File(first.root, "media.srsb")
                first.archive.export(first.archive.create(), Uri.fromFile(backup).toString())
                second.archive.restore(second.archive.prepare(Uri.fromFile(backup).toString()).id, false)
                val saved = checkNotNull(second.media.saved(id, "${server.base}/$path"))
                assertTrue(saved.complete)
                assertTrue(saved.bytes > 0)
                server.close()
                withContext(Dispatchers.Main) {
                    val item = MediaItem.Builder().setUri(saved.url).setMimeType(saved.mime)
                        .setStreamKeys(decodeStreamKeys(saved.tracks.orEmpty())).build()
                    val player = ExoPlayer.Builder(context).setMediaSourceFactory(
                        DefaultMediaSourceFactory(
                            deps.media().dataSource(saved.taskId, directory = second.media.directory(id, saved.url)),
                        ),
                    ).build()
                    try {
                        player.setMediaItem(item)
                        player.prepare()
                        player.play()
                        withTimeout(15_000) {
                            while (player.currentPosition < 800) {
                                check(player.playerError == null) { player.playerError.toString() }
                                delay(50)
                            }
                        }
                        player.seekTo(3000)
                        withTimeout(10_000) {
                            while (player.playbackState != Player.STATE_ENDED) {
                                check(player.playerError == null) { player.playerError.toString() }
                                delay(50)
                            }
                        }
                    } finally {
                        player.release()
                    }
                }
                second.media.release(id)
            } finally {
                server.close()
                first.close()
                second.close()
            }
        }
    }

    @Test fun visibleArticleOpensErudaNativeImageViewerAndExistingMediaService() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, ContentWorkflowDependencies::class.java)
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.rgb(23, 79, 51))
        val png = java.io.ByteArrayOutputStream().use { out ->
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
        AssetFixtureServer(mapOf("/cover.png" to png)).use { server ->
            try {
                deps.contents().import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", server.base)
                        put("sourceName", "原生媒体接入验收")
                        put("singleUrl", true)
                        put("enabled", false)
                        put("cacheFirst", true)
                        put(
                            "startHtml",
                            "<p>文章朗读正文</p><img src='${server.base}/cover.png'><audio controls src='${server.base}/dash/audio.mpd'></audio>",
                        )
                    }.toString(),
                )
                val id = deps.contents().refresh(server.base).articles.single().id
                deps.contents().loadArticle(id)
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { activity ->
                        activity.setContent {
                            ShenReadTheme { SubscriptionsScreen({}, {}, readerTools = { SubscriptionReaderTools(it) }) }
                        }
                    }
                    waitText("订阅源")
                    compose.onNodeWithText("订阅源").performClick()
                    waitText("原生媒体接入验收")
                    compose.onNodeWithText("原生媒体接入验收").performClick()
                    val row = hasText("原生媒体接入验收") and hasAnyAncestor(hasTestTag("subscription-article-list")) and
                        SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnLongClick)
                    compose.waitUntil(10_000) { compose.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNode(row).performClick()
                    waitText("朗读")
                    waitText("播放音频")
                    compose.onNodeWithText("网页控制台").performClick()
                    val console = AtomicReference("")
                    compose.waitUntil(10_000) {
                        scenario.onActivity { activity ->
                            findWebView(activity.window.decorView)?.evaluateJavascript(
                                "Boolean(window.__shenreadEruda && document.getElementById('eruda'))",
                            ) { console.set(it) }
                        }
                        console.get() == "true"
                    }
                    capture("subscription-eruda.png")
                    compose.onNodeWithText("关闭网页控制台").performClick()
                    compose.onNodeWithText("查看图片 1").performClick()
                    compose.onNodeWithText("图片 1").performClick()
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithTag(
                            "reader-image-ready",
                            useUnmergedTree = true,
                        ).fetchSemanticsNodes().isNotEmpty()
                    }
                    capture("subscription-native-image.png")
                    androidx.test.espresso.Espresso.pressBack()
                    compose.onNodeWithText("播放音频").performClick()
                    compose.waitUntil(15_000) {
                        var playing = false
                        scenario.onActivity {
                            playing = BookMediaService.playback.value.bookId == "article:$id" &&
                                BookMediaService.playback.value.player?.isPlaying == true
                        }
                        playing
                    }
                    capture("subscription-native-player.png")
                    compose.onNodeWithText("停止播放").performClick()
                    waitText("朗读")
                }
            } finally {
                context.stopService(android.content.Intent(context, BookMediaService::class.java))
                deps.contents().remove(server.base)
                deps.contents().deleteArticles(deps.contents().observeArticles(server.base).first().map { it.id })
            }
        }
    }
    private fun capture(name: String) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val bitmap = automation.takeScreenshot()
        val file = File(context.getExternalFilesDir(null), name)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        automation.executeShellCommand("mkdir -p /data/local/tmp/shenread-subscription-captures").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
        automation.executeShellCommand(
            "cp ${file.absolutePath} /data/local/tmp/shenread-subscription-captures/$name",
        ).use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }
    private fun waitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    private fun findWebView(view: android.view.View): android.webkit.WebView? = when (view) {
        is android.webkit.WebView -> view
        is android.view.ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findWebView(view.getChildAt(it)) }
        else -> null
    }
    private class MediaWorkspace(base: Context, downloader: AdaptiveMediaDownloader) : AutoCloseable {
        val root = File(base.cacheDir, "article-media-test-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        }
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        val media = ContentOfflineMediaStore(context, downloader)
        private val images = object : BookImageRepository {
            override suspend fun prepare(request: BookImageRequest): PreparedBookImage =
                error("No images in this fixture")
            override suspend fun load(image: PreparedBookImage): ByteArray = error("No images in this fixture")
        }
        val assets = ContentOfflineAssets(context, images, DirectFileDownloader(), OkHttpHostServices(5), media)
        val journal = ContentStateJournal(db, WebDavAccountStore(context))
        val parser = ContentSourceParser(HostServices.Empty)
        val repo = RoomContentSubscriptions(db, parser, Dispatchers.IO, assets, journal)
        val queue = io.shenread.core.data.repository.ContentOfflineQueue(db, repo, assets, parser)
        val archive = ContentSubscriptionArchive(context, db, assets, journal)
        override fun close() {
            db.close()
            root.deleteRecursively()
        }
    }
}
