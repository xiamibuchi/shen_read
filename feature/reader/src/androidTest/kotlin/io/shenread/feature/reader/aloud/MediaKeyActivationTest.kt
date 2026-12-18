package io.shenread.feature.reader.aloud

import android.media.AudioAttributes
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.*
import org.junit.Test

class MediaKeyActivationTest {
    @Test fun systemRoutesHeadsetPauseToOurSessionAfterEngineIndependentActivation() = runBlocking {
        withContext(Dispatchers.Main) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val session = MediaSession(instrumentation.targetContext, "TtsMediaKeyTest")
            val activation = MediaKeyActivation(attributes)
            val paused = CompletableDeferred<Boolean>()
            try {
                session.setPlaybackToLocal(attributes)
                session.setCallback(object : MediaSession.Callback() {
                    override fun onPause() {
                        paused.complete(true)
                    }
                })
                session.setPlaybackState(
                    PlaybackState.Builder().setActions(PlaybackState.ACTION_PAUSE)
                        .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build(),
                )
                session.isActive = true
                activation.play()
                // The one-shot track has already been released; media keys must still reach the session.
                delay(500)
                withContext(Dispatchers.IO) {
                    ParcelFileDescriptor.AutoCloseInputStream(
                        instrumentation.uiAutomation.executeShellCommand("cmd media_session dispatch pause"),
                    ).use { it.readBytes() }
                }
                assertThat(withTimeout(5000) { paused.await() }).isTrue()
            } finally {
                activation.close()
                session.release()
            }
        }
    }
}
