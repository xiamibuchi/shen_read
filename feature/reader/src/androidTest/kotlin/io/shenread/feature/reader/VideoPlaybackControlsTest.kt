@file:Suppress("MagicNumber")

package io.shenread.feature.reader

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class VideoPlaybackControlsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun episodeGridKeepsTheCurrentEpisodeAndOpensTheFullDirectory() {
        var selection = -1
        var more = false
        val chapters = (0 until 30).map { BookChapter(BookId("video-test"), it, "第${it + 1}集") }
        compose.setContent { MaterialTheme { VideoEpisodeGrid(chapters, 0, { selection = it }, { more = true }) } }
        compose.onNodeWithText("第1集").performTouchInput { click() }
        compose.runOnIdle { assertEquals(-1, selection) }
        compose.onNodeWithText("第2集").performClick()
        compose.runOnIdle { assertEquals(1, selection) }
        compose.onNodeWithText("更多集数").performClick()
        compose.runOnIdle { assertTrue(more) }
    }

    @Test fun nativePlayerRetainsPauseDanmakuFullscreenAndBackControls() {
        val directory = File(compose.activity.cacheDir, "video-controls-" + java.util.UUID.randomUUID()).apply {
            mkdirs()
        }
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        for (name in listOf("video.m3u8", "video0.ts", "video1.ts", "video2.ts", "video3.ts")) {
            assets.open("download-fixtures/hls/$name").use { input ->
                File(directory, name).outputStream().use(input::copyTo)
            }
        }
        val clip = File(directory, "video.m3u8")
        lateinit var player: ExoPlayer
        lateinit var state: VideoScreenState
        var landscape by mutableStateOf(false)
        var back = false
        var more = false
        val ready = java.util.concurrent.atomic.AtomicBoolean(false)
        compose.runOnUiThread {
            player = ExoPlayer.Builder(compose.activity).build()
            state = VideoScreenState(compose.activity)
            player.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    state.playing = isPlaying
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) state.duration = player.duration.coerceAtLeast(0L)
                    ready.set(playbackState == Player.STATE_READY)
                }
            })
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(clip)))
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.prepare()
        }
        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(
                        LocalReaderOrientation provides ReaderOrientation(landscape) {
                            landscape = !landscape
                        },
                    ) {
                        VideoPlayerSurface(player, state, emptyList(), Modifier.height(250.dp).testTag("video"), {
                            back =
                                true
                        }, { more = true })
                    }
                }
            }
            compose.waitUntil(10_000) { ready.get() }
            compose.runOnIdle { assertTrue("Seek regression requires a real known duration", state.duration > 0L) }
            compose.onNodeWithTag("video").performTouchInput { click() }
            compose.waitUntil(5_000) {
                compose.onAllNodesWithContentDescription("播放").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("播放").performClick()
            compose.waitUntil(5_000) { state.playing }
            compose.onNodeWithContentDescription("暂停").performClick()
            compose.waitUntil(5_000) { !state.playing }
            var sought = false
            compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
                .performSemanticsAction(SemanticsActions.SetProgress) { sought = it(.5f) }
            assertTrue("Seek control must accept progress changes", sought)
            compose.runOnUiThread {
                assertTrue(kotlin.math.abs(state.duration / 2 - player.currentPosition) <= 250L)
            }
            compose.onNodeWithContentDescription("隐藏弹幕").performClick()
            compose.onNodeWithContentDescription("显示弹幕").assertExists()
            compose.onNodeWithContentDescription("全屏").performClick()
            compose.onNodeWithContentDescription("退出全屏").performClick()
            compose.onNodeWithContentDescription("更多").performClick()
            compose.onNodeWithContentDescription("返回").performClick()
            compose.runOnIdle {
                assertTrue(back && more)
                assertFalse(landscape)
            }
            capture()
        } finally {
            compose.runOnUiThread { player.release() }
            directory.deleteRecursively()
        }
    }

    @Test fun longPressRestoresTheOriginalSpeedEvenAfterPlaybackPollingObservedTheBoost() {
        compose.runOnUiThread {
            val player = ExoPlayer.Builder(compose.activity).build()
            try {
                val state = VideoScreenState(compose.activity)
                player.setPlaybackSpeed(1.25f)
                state.boostPlayback(player, true)
                assertEquals(2f, player.playbackParameters.speed)
                state.speed = player.playbackParameters.speed
                state.boostPlayback(player, false)
                assertEquals(1.25f, player.playbackParameters.speed)
                state.boostPlayback(player, false)
                assertEquals(1.25f, player.playbackParameters.speed)
            } finally {
                player.release()
            }
        }
    }

    private fun capture() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val file = File(compose.activity.getExternalFilesDir(null), "video-controls.png")
        automation.takeScreenshot().let { bitmap ->
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
        automation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/shenread-video-controls.png").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }
}
