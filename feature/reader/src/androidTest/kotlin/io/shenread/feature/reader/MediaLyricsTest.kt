@file:Suppress("MagicNumber")

package io.shenread.feature.reader

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import io.mockk.*
import io.shenread.core.data.repository.MediaLyricsRepository
import io.shenread.core.data.repository.PlaybackCoordinator
import io.shenread.core.datastore.LyricOffsetStore
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.*
import io.shenread.feature.reader.media.MediaLyricsViewModel
import io.shenread.feature.reader.media.PlaybackViewModel
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import java.io.File

class MediaLyricsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val lyrics = LrcParser.parse("[00:01]第一行歌词\n[00:02]正在播放的歌词\n[00:03]下一行歌词")

    @Test fun playbackSnapshotDrivesSeekPauseAndSourceIsolation() {
        val repository = mockk<MediaLyricsRepository>()
        val offsets = mockk<LyricOffsetStore>()
        coEvery { repository.load(any(), any(), any()) } returns lyrics
        coEvery { offsets.read(any()) } returns 0L
        val model = MediaLyricsViewModel(repository, offsets)
        val coordinator = PlaybackCoordinator()
        val playback = PlaybackViewModel(coordinator)
        val content = ChapterContent(BookChapter(BookId("lyrics"), 0, "歌曲"), "", sourceKey = "source-a")
        val snapshot = PlaybackSession(contentId = "lyrics", sourceKey = "source-a", positionMs = 1500)
        try {
            compose.runOnUiThread { coordinator.publish(PlaybackKind.MEDIA, snapshot) }
            compose.setContent {
                ShenReadTheme(darkTheme = false, dynamicColor = false) {
                    Surface {
                        Column(Modifier.padding(16.dp)) {
                            MediaLyrics(
                                content,
                                ChapterBody.Media("https://example.org/audio", lyric = "lyrics"),
                                model,
                                playback,
                            )
                        }
                    }
                }
            }
            compose.waitUntil(5000) { compose.onAllNodesWithTag("lrc-panel").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("lrc-line-0").assertIsSelected()
            compose.runOnIdle {
                coordinator.publish(PlaybackKind.MEDIA, snapshot.copy(positionMs = 2500, playing = true, speed = 2f))
            }
            compose.onNodeWithTag("lrc-line-1").assertIsSelected()
            compose.runOnIdle { coordinator.publish(PlaybackKind.MEDIA, snapshot.copy(positionMs = 2500)) }
            compose.onNodeWithTag("lrc-line-1").assertIsSelected()
            compose.runOnIdle { coordinator.publish(PlaybackKind.MEDIA, snapshot.copy(sourceKey = "source-b")) }
            compose.onNodeWithTag("lrc-line-0").assertIsNotSelected()
            compose.onNodeWithTag("lrc-line-1").assertIsNotSelected()
            compose.runOnIdle { coordinator.publish(PlaybackKind.MEDIA, snapshot) }
            compose.onNodeWithTag("lrc-line-0").assertIsSelected()
        } finally {
            compose.runOnUiThread {
                model.viewModelScope.cancel()
                playback.viewModelScope.cancel()
            }
        }
    }

    @Test fun manualOffsetChangesHighlightAndResetsInLightAndDarkThemes() {
        var delay by mutableLongStateOf(0)
        var dark by mutableStateOf(false)
        compose.setContent {
            ShenReadTheme(darkTheme = dark, dynamicColor = false) {
                Surface {
                    Column(Modifier.padding(16.dp)) { LrcLyricsPanel(lyrics, 1750, delay, { delay = it }) }
                }
            }
        }
        compose.onNodeWithTag("lrc-line-0").assertIsSelected()
        compose.onNodeWithText("提前 0.5 秒").performClick()
        compose.onNodeWithText("歌词提前 0.5 秒").assertIsDisplayed()
        compose.onNodeWithTag("lrc-line-1").assertIsSelected()
        capture("lyrics-light.png")
        compose.runOnIdle { dark = true }
        compose.onNodeWithTag("lrc-line-1").assertIsSelected()
        capture("lyrics-dark.png")
        compose.onNodeWithText("延后 0.5 秒").performClick()
        compose.onNodeWithTag("lrc-line-0").assertIsSelected()
        compose.onNodeWithText("延后 0.5 秒").performClick()
        compose.onNodeWithText("歌词延后 0.5 秒").assertIsDisplayed()
        compose.onNodeWithText("重置偏移").performClick()
        compose.onNodeWithText("歌词时间偏移：0 秒").assertIsDisplayed()
        compose.onNodeWithText("重置偏移").assertIsNotEnabled()
    }

    private fun capture(name: String) {
        val image = compose.onNodeWithTag("lrc-panel").captureToImage().asAndroidBitmap()
        val directory = File(compose.activity.getExternalFilesDir(null), "lyrics-captures").apply { mkdirs() }
        val file = File(directory, name)
        file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("cp ${file.absolutePath} /data/local/tmp/shenread-$name").use {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
        }
    }
}
