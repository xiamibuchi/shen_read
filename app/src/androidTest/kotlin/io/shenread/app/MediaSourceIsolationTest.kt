@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.content.Context
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.*
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.data.repository.PlaybackCoordinator
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.datastore.MediaPositionStore
import io.shenread.core.domain.usecase.PrepareSearchHitForReadingUseCase
import io.shenread.core.model.book.*
import io.shenread.core.model.source.SearchHit
import io.shenread.feature.reader.media.BookMediaService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

@EntryPoint
@InstallIn(SingletonComponent::class)
interface PlaybackTestDependencies {
    fun books(): BookRepository
    fun sources(): BookSourceRepository
    fun chapters(): ChapterRepository
    fun contents(): ContentSubscriptions
    fun downloads(): BookAssetDownloads
    fun database(): ShenReadDatabase
    fun positions(): LocalBookRepository
    fun mediaPositions(): MediaPositionStore
    fun playback(): PlaybackCoordinator
    fun publications(): LocalPublicationRepository
    fun speechSettings(): io.shenread.core.data.repository.ReadAloudSettingsRepository
    fun appearance(): AppearanceSettingsStore
    fun parser(): SourceParser
    fun prepareReading(): PrepareSearchHitForReadingUseCase
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltAndroidTest
class MediaSourceIsolationTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val deps get() = EntryPointAccessors.fromApplication(context, PlaybackTestDependencies::class.java)

    @Test fun mixedSourceResultsOpenAudioAndVideoPlayers() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val list = """
            <li><a href="/book" data-type="text">文字书</a></li>
            <li><a href="/mixed.wav" data-type="audio">音频</a></li>
            <li><a href="/hls/video.m3u8" data-type="video">视频</a></li>
        """.trimIndent().toByteArray()
        AssetFixtureServer(mapOf("/mixed" to list, "/mixed.wav" to wav())).use { server ->
            deps.sources().import(
                """
                {
                  "bookSourceUrl": "${server.base}", "bookSourceName": "混合媒体验收源", "searchUrl": "/mixed",
                  "ruleSearch": {"bookList": "li", "name": "a@text", "bookUrl": "a@href", "bookType": "a@data-type"}
                }
                """.trimIndent(),
            )
            val ids = mutableListOf<BookId>()
            try {
                val source = requireNotNull(deps.sources().getSource(server.base))
                val hits = deps.parser().search(source, "关键词")
                for (hit in hits) {
                    ids += deps.prepareReading()(SearchHit(hit, source.url, source.name, source.type))
                }
                assertEquals(
                    listOf(BookType.TEXT, BookType.AUDIO, BookType.VIDEO),
                    ids.map {
                        deps.books().getBook(it)?.type
                    },
                )
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    openAudioReader(scenario, ids[1])
                    awaitPlayback(ids[1].value, server.base + "/mixed.wav")
                    scenario.onActivity { io.shenread.core.common.share.PendingReadAloud.post(ids[2].value) }
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("video-reader").fetchSemanticsNodes().isNotEmpty()
                    }
                    awaitPlayback(ids[2].value, server.base + "/hls/video.m3u8")
                }
            } finally {
                stopPlayback()
                ids.forEach { deps.books().remove(it) }
                deps.sources().delete(server.base)
            }
        }
    }

    @Test fun sameBookAndEpisodeAfterSourceChangeCannotReuseOldQueueTimeOrDownload() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        AssetFixtureServer(mapOf("/first.wav" to wav(), "/second.wav" to wav())).use { server ->
            val original = Book(
                BookId("media-isolation:" + UUID.randomUUID()), "换源音频验收", "作者", server.base + "/source-a",
                null, null, 0, 2, null, null, 0, sourceBookUrl = server.base + "/book-a", type = BookType.AUDIO,
            )
            val target = original.copy(
                origin = server.base + "/source-b",
                sourceBookUrl = server.base + "/book-b",
                totalChapterCount = 1,
            )
            val first = BookChapter(original.id, 0, "第一集", url = server.base + "/first.wav")
            val second = first.copy(url = server.base + "/second.wav")
            val sources = listOf(original, target).joinToString(",", "[", "]") {
                org.json.JSONObject().put("bookSourceUrl", it.origin).put("bookSourceName", it.origin)
                    .put("bookSourceType", 1).toString()
            }
            var download: Long? = null
            try {
                deps.sources().import(sources)
                deps.books().upsert(original)
                deps.chapters().cacheChapters(original.id, listOf(first, first.copy(index = 1, title = "第二集")))
                ActivityScenario.launch(MainActivity::class.java).use {
                    BookMediaService.start(context, original.id.value, 0)
                    awaitPlayback(original.id.value, first.url!!)
                    withContext(Dispatchers.Main) {
                        val player = requireNotNull(BookMediaService.playback.value.player)
                        player.volume = 0f
                        player.seekTo(4500L)
                        player.pause()
                    }
                    await { deps.positions().position(original.id)?.offset == 4500L }
                    download = deps.downloads().enqueue(original.id, first.url!!, 0, schedule = false)
                    deps.database().downloadTaskDao().state(download!!, "COMPLETED")
                    assertNotNull(deps.downloads().completedTask(original, 0, first.url))
                    deps.books().changeSource(target, original, listOf(second))
                    BookMediaService.start(context, original.id.value, 0)
                    awaitPlayback(original.id.value, second.url!!)
                    withContext(Dispatchers.Main) {
                        val player = requireNotNull(BookMediaService.playback.value.player)
                        player.volume = 0f
                        assertTrue("Old time must not carry to a different source", player.currentPosition < 2500L)
                        assertEquals("Old preloads must not survive the source change", 1, player.mediaItemCount)
                        assertEquals(
                            ReadingSource.key(target.origin, target.sourceBookUrl),
                            BookMediaService.playback.value.sourceKey,
                        )
                    }
                    assertNull(deps.downloads().completedTask(target, 0, second.url))
                    assertEquals("COMPLETED", deps.database().downloadTaskDao().get(download!!)?.state)
                }
            } finally {
                stopPlayback()
                download?.let { deps.database().downloadTaskDao().delete(it) }
                deps.books().remove(original.id)
                deps.sources().delete(original.origin)
                deps.sources().delete(target.origin)
            }
        }
    }

    @Test fun articleMediaHaveIndependentPositionsAndDoNotOverwriteArticleScroll() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        AssetFixtureServer(mapOf("/one.wav" to wav(), "/two.wav" to wav())).use { server ->
            val source = server.base + "/article-source"
            var articleId: String? = null
            try {
                deps.contents().import(
                    org.json.JSONObject().apply {
                        put("sourceUrl", source)
                        put("sourceName", "文章媒体进度验收")
                        put("singleUrl", true)
                        put("enabled", false)
                        put("cacheFirst", true)
                        put(
                            "startHtml",
                            "<audio src='${server.base}/one.wav'></audio><audio src='${server.base}/two.wav'></audio>",
                        )
                    }.toString(),
                )
                val article = deps.contents().refresh(source).articles.single()
                articleId = article.id
                deps.contents().loadArticle(article.id)
                deps.contents().position(article.id, .37f)
                ActivityScenario.launch(MainActivity::class.java).use {
                    BookMediaService.article(context, article.id, server.base + "/one.wav", false)
                    awaitPlayback("article:${article.id}", server.base + "/one.wav")
                    withContext(Dispatchers.Main) {
                        requireNotNull(BookMediaService.playback.value.player).apply {
                            volume = 0f
                            seekTo(3500)
                            pause()
                        }
                    }
                    val key = MediaIdentity.article(source, article.id, server.base + "/one.wav").key
                    await { deps.mediaPositions().read(key) == 3500L }
                    BookMediaService.article(context, article.id, server.base + "/two.wav", false)
                    awaitPlayback("article:${article.id}", server.base + "/two.wav")
                    withContext(Dispatchers.Main) {
                        val player = requireNotNull(BookMediaService.playback.value.player)
                        player.volume = 0f
                        assertTrue(player.currentPosition < 2000L)
                    }
                    assertEquals(.37f, deps.contents().article(article.id)!!.scrollFraction)
                    BookMediaService.article(context, article.id, server.base + "/one.wav", false)
                    awaitPlayback("article:${article.id}", server.base + "/one.wav")
                    withContext(Dispatchers.Main) {
                        assertTrue(requireNotNull(BookMediaService.playback.value.player).currentPosition >= 3500L)
                    }
                }
            } finally {
                stopPlayback()
                deps.contents().remove(source)
                articleId?.let { deps.contents().deleteArticles(listOf(it)) }
            }
        }
    }

    @Test fun localAudioImportUsesTheSharedMediaServiceAndKeepsTheOriginal() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val original = java.io.File(context.cacheDir, "local-playback-${UUID.randomUUID()}.wav").apply {
            writeBytes(wav())
        }
        var id: BookId? = null
        try {
            val preview = deps.publications().prepare(android.net.Uri.fromFile(original).toString())
            assertTrue(preview is LocalPublicationPreview.Media)
            val imported = deps.publications().commit(preview, null)
            id = imported.bookId
            assertEquals(BookType.AUDIO, deps.books().getBook(imported.bookId)?.type)
            val content = requireNotNull(deps.chapters().getContent(imported.bookId, 0))
            val body = content.body as ChapterBody.Media
            original.delete()
            val intent = android.content.Intent(context, MainActivity::class.java)
                .putExtra(io.shenread.core.common.share.PendingReadAloud.EXTRA_BOOK, imported.bookId.value)
            ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                BookMediaService.start(context, imported.bookId.value, 0)
                awaitPlayback(imported.bookId.value, body.url)
                withContext(Dispatchers.Main) { requireNotNull(BookMediaService.playback.value.player).volume = 0f }
                assertTrue(java.io.File(android.net.Uri.parse(body.url).path!!).isFile)
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithContentDescription("暂停").fetchSemanticsNodes().isNotEmpty()
                }
                capture("local-audio.png")
                val player = withContext(Dispatchers.Main) { BookMediaService.playback.value.player }
                if (android.os.Build.VERSION.SDK_INT >= 31) {
                    withContext(Dispatchers.Main) {
                        context.getSystemService(android.app.UiModeManager::class.java)
                            .setApplicationNightMode(android.app.UiModeManager.MODE_NIGHT_YES)
                    }
                    compose.waitUntil(10_000) {
                        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                        try {
                            val pixel = bitmap.getPixel(20, bitmap.height / 2)
                            android.graphics.Color.red(pixel) < 80 && android.graphics.Color.green(pixel) < 80 &&
                                android.graphics.Color.blue(pixel) < 80
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    capture("local-audio-dark.png")
                }
                scenario.onActivity {
                    it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                compose.waitUntil(10_000) {
                    val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
                    val control = compose.onNodeWithContentDescription("暂停").fetchSemanticsNode().boundsInRoot
                    root.width > root.height && control.center.x > root.center.x
                }
                compose.waitForIdle()
                compose.onNodeWithContentDescription("暂停").assertIsDisplayed()
                waitRenderedPlaybackControl()
                withContext(Dispatchers.Main) { assertSame(player, BookMediaService.playback.value.player) }
                capture("local-audio-landscape.png")
            }
        } finally {
            stopPlayback()
            id?.let { deps.books().remove(it) }
            original.delete()
        }
    }

    @Test fun audioPausesOnExitUntilEnabledThenShowsAnInteractiveBubbleAndNotification() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val appearance = deps.appearance()
        val previousDynamicColor = appearance.dynamicColor.first()
        val file = java.io.File(context.cacheDir, "background-${UUID.randomUUID()}.wav").apply { writeBytes(wav()) }
        var imported: BookId? = null
        try {
            appearance.setDynamicColor(false)
            val preview = deps.publications().prepare(android.net.Uri.fromFile(file).toString())
            val result = deps.publications().commit(preview, null)
            val id = result.bookId.also { imported = it }
            val url = (requireNotNull(deps.chapters().getContent(id, 0)).body as ChapterBody.Media).url
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                compose.onNodeWithTag("root-tab-0").assertIsDisplayed()
                openAudioReader(scenario, id)
                awaitPlayback(id.value, url, "Audio starts in the reader")
                val player = withContext(Dispatchers.Main) {
                    requireNotNull(BookMediaService.playback.value.player).apply {
                        volume = 0f
                        repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                    }
                }
                assertFalse(deps.playback().media.value.backgroundPlayback)
                val audioTitle = deps.books().getBook(id)?.name
                await("Audio notification uses the fixed app theme, work title and seek controls") {
                    val controller = activePlaybackNotification(context, "book-media-playback")
                    val metadata = controller?.metadata
                    metadata?.description?.title?.toString() == audioTitle &&
                        metadata?.description?.iconBitmap.matchesPlaybackTheme(context, dynamicColor = false) &&
                        controller?.playbackState?.customActions?.map { it.name.toString() }
                            ?.containsAll(listOf("后退 10 秒", "快进 10 秒")) == true
                }
                appearance.setDynamicColor(true)
                await("Audio notification switches to dynamic color during playback") {
                    activePlaybackNotification(context, "book-media-playback")?.metadata?.description?.iconBitmap
                        .matchesPlaybackTheme(context, dynamicColor = true)
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                await("Leaving the app pauses audio by default") {
                    withContext(Dispatchers.Main) { !player.playWhenReady }
                }
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                compose.onNodeWithContentDescription("播放").performClick()
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                await("Leaving the player pauses audio by default") {
                    withContext(Dispatchers.Main) { !player.playWhenReady }
                }
                compose.onNodeWithTag("playback-bubble").assertDoesNotExist()

                openAudioReader(scenario, id)
                compose.onNodeWithContentDescription("播放").performClick()
                compose.onNodeWithText("后台播放").performClick()
                assertTrue(deps.playback().media.value.backgroundPlayback)
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                val bubble = compose.onNodeWithTag("playback-bubble").assertIsDisplayed()
                val right = bubble.fetchSemanticsNode().boundsInRoot.center.x
                bubble.performTouchInput {
                    down(center)
                    moveBy(androidx.compose.ui.geometry.Offset(-right * .8f, -80f), delayMillis = 400)
                    up()
                }
                assertTrue(bubble.fetchSemanticsNode().boundsInRoot.center.x < right / 2f)
                val tucked = hasTestTag("playback-bubble") and SemanticsMatcher.expectValue(
                    androidx.compose.ui.semantics.SemanticsProperties.StateDescription,
                    "已贴边收起",
                )
                compose.waitUntil(10_000) { compose.onNode(tucked).isDisplayed() }
                compose.mainClock.advanceTimeBy(300)
                capture("background-playback-tucked.png")
                bubble.performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .25f, centerY)) }
                compose.onNodeWithTag("playback-mini").assertIsDisplayed()
                capture("background-playback-panel.png")
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
                awaitPlayback(id.value, url, "Explicit background playback survives leaving the app")
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                if (!compose.onNodeWithTag("playback-mini").isDisplayed()) bubble.performClick()
                compose.onNodeWithContentDescription("结束后台播放").performClick()
                await("Closing the floating player stops the service") {
                    BookMediaService.playback.value.player == null
                }
                bubble.assertDoesNotExist()
            }
        } finally {
            stopPlayback()
            appearance.setDynamicColor(previousDynamicColor)
            imported?.let { deps.books().remove(it) }
            file.delete()
        }
    }

    @Test fun videoPipAndAudioOnlyKeepTheSamePlayerPositionAndSpeed() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val dynamicColor = deps.appearance().dynamicColor.first()
        AssetFixtureServer().use { server ->
            val book = Book(
                BookId("pip-video:" + UUID.randomUUID()), "小窗播放验收", "", server.base,
                null, null, 0, 2, null, null, 0, type = BookType.VIDEO,
            )
            try {
                deps.sources().import(
                    org.json.JSONObject().apply {
                        put("bookSourceUrl", book.origin)
                        put("bookSourceName", "小窗验收源")
                        put("bookSourceType", 4)
                    }.toString(),
                )
                deps.books().upsert(book)
                deps.chapters().cacheChapters(
                    book.id,
                    listOf(
                        BookChapter(
                            book.id,
                            0,
                            "第一集",
                            url =
                                server.base + "/hls/video.m3u8",
                        ),
                        BookChapter(book.id, 1, "第二集", url = server.base + "/hls/video.m3u8?episode=2"),
                    ),
                )
                val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
                    .putExtra(io.shenread.core.common.share.PendingReadAloud.EXTRA_BOOK, book.id.value)
                ActivityScenario.launch<MainActivity>(intent).use { scenario ->
                    compose.waitForIdle()
                    compose.waitUntil(15_000) {
                        compose.onAllNodesWithTag("video-reader").fetchSemanticsNodes().isNotEmpty()
                    }
                    awaitPlayback(book.id.value, server.base + "/hls/video.m3u8")
                    await("Video notification uses the app theme, episode title and next episode action") {
                        val controller = activePlaybackNotification(context, "book-media-playback")
                        val metadata = controller?.metadata
                        metadata?.description?.title?.toString() == book.name &&
                            metadata.description.subtitle?.toString() == "第一集" &&
                            metadata.description.iconBitmap.matchesPlaybackTheme(context, dynamicColor) &&
                            controller?.playbackState?.customActions?.any { it.name.toString() == "下一集" } == true
                    }
                    val player = withContext(Dispatchers.Main) {
                        requireNotNull(BookMediaService.playback.value.player).apply {
                            volume = 0f
                            repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE
                            setPlaybackSpeed(1.25f)
                        }
                    }
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("仅听声音").fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithText("仅听声音").performClick()
                    await { withContext(Dispatchers.Main) { deps.playback().state.value.audioOnly } }
                    val rendered = CompletableDeferred<Unit>()
                    val renderedListener = object : androidx.media3.common.Player.Listener {
                        override fun onRenderedFirstFrame() {
                            rendered.complete(Unit)
                        }
                    }
                    withContext(Dispatchers.Main) { player.addListener(renderedListener) }
                    compose.onNodeWithText("恢复画面").performClick()
                    await { withContext(Dispatchers.Main) { !deps.playback().state.value.audioOnly } }
                    try {
                        withTimeout(15_000) { rendered.await() }
                    } finally {
                        withContext(Dispatchers.Main) { player.removeListener(renderedListener) }
                    }
                    compose.waitForIdle()
                    capture("video-player.png")
                    compose.onNodeWithText("后台播放（仅声音）").performClick()
                    scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                    await("Video keeps playing in audio-only background mode") {
                        withContext(Dispatchers.Main) {
                            player.isPlaying &&
                                androidx.media3.common.C.TRACK_TYPE_VIDEO in
                                player.trackSelectionParameters.disabledTrackTypes
                        }
                    }
                    scenario.onActivity { io.shenread.core.common.share.PendingReadAloud.post(book.id.value) }
                    compose.waitUntil(10_000) { compose.onNodeWithTag("video-reader").isDisplayed() }
                    await("Opening the video restores its video track") {
                        withContext(Dispatchers.Main) {
                            androidx.media3.common.C.TRACK_TYPE_VIDEO !in
                                player.trackSelectionParameters.disabledTrackTypes
                        }
                    }
                    compose.onNodeWithText("小窗播放").performClick()
                    await("Video must enter picture-in-picture") {
                        var pip = false
                        scenario.onActivity { pip = it.isInPictureInPictureMode }
                        pip
                    }
                    capture("video-pip.png")
                    withContext(Dispatchers.Main) {
                        assertSame(player, BookMediaService.playback.value.player)
                        assertEquals(1.25f, player.playbackParameters.speed)
                        assertTrue(player.isPlaying)
                    }
                    // Restore the same task through its existing notification/deep-link behavior.
                    context.startActivity(
                        requireNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
                            .putExtra(io.shenread.core.common.share.PendingReadAloud.EXTRA_BOOK, book.id.value),
                    )
                    await("Returning to the app must leave picture-in-picture") {
                        var pip = true
                        scenario.onActivity { pip = it.isInPictureInPictureMode }
                        !pip
                    }
                    withContext(Dispatchers.Main) {
                        assertSame(player, BookMediaService.playback.value.player)
                        assertEquals(1.25f, player.playbackParameters.speed)
                    }
                }
            } finally {
                stopPlayback()
                deps.books().remove(book.id)
                deps.sources().delete(book.origin)
            }
        }
    }

    @Test fun mediaAndSpeechPreviewShareOneOwnerAndCannotPlayTogether() = runBlocking {
        hilt.inject()
        initializeTestWorkManager(context)
        val settings = deps.speechSettings()
        val originalSettings = settings.settings.first()
        AssetFixtureServer(mapOf("/shared.wav" to wav())).use { server ->
            val book = Book(
                BookId("media-speech:" + UUID.randomUUID()), "播放互斥验收", "", server.base,
                null, null, 0, 1, null, null, 0, type = BookType.AUDIO,
            )
            val url = server.base + "/shared.wav"
            try {
                settings.update(
                    io.shenread.core.model.settings.ReadAloudSettings("io.shenread.feature.reader.test", "fixture.zh"),
                )
                deps.sources().import(
                    org.json.JSONObject().put("bookSourceUrl", book.origin).put("bookSourceName", "播放互斥源")
                        .put("bookSourceType", 1).toString(),
                )
                deps.books().upsert(book)
                deps.chapters().cacheChapters(book.id, listOf(BookChapter(book.id, 0, "第一集", url = url)))
                ActivityScenario.launch(MainActivity::class.java).use {
                    BookMediaService.start(context, book.id.value, 0)
                    awaitPlayback(book.id.value, url)
                    withContext(Dispatchers.Main) { BookMediaService.playback.value.player?.volume = 0f }
                    io.shenread.feature.reader.aloud.ReadAloudService.command(
                        context,
                        io.shenread.feature.reader.aloud.ReadAloudService.PREVIEW,
                    )
                    await("Speech preview must pause the media driver") {
                        withContext(Dispatchers.Main) {
                            val speech = io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value
                            speech.isPlaying && speech.isPreview && !speech.isLoading &&
                                deps.playback().owns(PlaybackKind.SPEECH) &&
                                BookMediaService.playback.value.player?.isPlaying == false
                        }
                    }
                    BookMediaService.start(context, book.id.value, 0)
                    awaitPlayback(book.id.value, url)
                    await("Resuming media must pause speech without changing the current owner") {
                        withContext(Dispatchers.Main) {
                            deps.playback().owns(PlaybackKind.MEDIA) &&
                                !io.shenread.feature.reader.aloud.ReadAloudStateHolder.state.value.isPlaying
                        }
                    }
                }
            } finally {
                io.shenread.feature.reader.aloud.ReadAloudService.stop(context)
                stopPlayback()
                settings.update(originalSettings)
                deps.books().remove(book.id)
                deps.sources().delete(book.origin)
            }
        }
    }

    private fun openAudioReader(scenario: ActivityScenario<MainActivity>, id: BookId) {
        scenario.onActivity { io.shenread.core.common.share.PendingReadAloud.post(id.value) }
        compose.waitUntil(15_000) { compose.onNodeWithTag("media-background-playback").isDisplayed() }
    }

    private suspend fun awaitPlayback(id: String, url: String, label: String = "Playback condition did not complete") =
        await(label) {
            withContext(Dispatchers.Main) {
                val state = BookMediaService.playback.value
                val player = state.player
                state.bookId == id && player?.isPlaying == true &&
                    player.currentMediaItem?.localConfiguration?.uri.toString() == url
            }
        }

    private fun waitRenderedPlaybackControl() = compose.waitUntil(10_000) {
        val control = compose.onNodeWithContentDescription("暂停").fetchSemanticsNode().boundsInRoot
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        try {
            if (bitmap.width <= bitmap.height) return@waitUntil false
            val pixel = bitmap.getPixel(control.center.x.toInt(), control.center.y.toInt())
            val channels =
                listOf(
                    android.graphics.Color.red(pixel),
                    android.graphics.Color.green(pixel),
                    android.graphics.Color.blue(pixel),
                )
            channels.max() - channels.min() > 30
        } finally {
            bitmap.recycle()
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val directory = java.io.File(context.getExternalFilesDir(null), "playback-captures").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        java.io.File(directory, name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            automation.executeShellCommand("mkdir -p /data/local/tmp/shenread-playback-captures").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
            val pipes = automation.executeShellCommandRw("dd of=/data/local/tmp/shenread-playback-captures/$name")
            android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).use {
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { it.readBytes() }
        }
        bitmap.recycle()
    }

    private suspend fun stopPlayback() {
        context.stopService(android.content.Intent(context, BookMediaService::class.java))
        await { withContext(Dispatchers.Main) { BookMediaService.playback.value.player == null } }
    }

    private suspend fun await(label: String = "Playback condition did not complete", condition: suspend () -> Boolean) {
        val completed = withTimeoutOrNull(15_000) {
            while (!condition()) delay(40)
            true
        }
        check(completed == true) { "$label; ${BookMediaService.playback.value.error.orEmpty()}" }
    }

    private fun wav(): ByteArray {
        val rate = 8000
        val bytes = rate * 20 * 2
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + bytes)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(rate)
            putInt(rate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(bytes)
            while (remaining() > 0) putShort(0)
        }.array()
    }
}
