package io.shenread.feature.reader.aloud

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

/** TTS plays under the engine's UID. Register our UID once so Android can route media keys to our session. */
internal class MediaKeyActivation(private val attributes: AudioAttributes) {
    private val handler = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null

    fun play() {
        close()
        val sound = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(SILENCE_BYTES).build()
        track = sound
        val written = sound.write(ByteArray(SILENCE_BYTES), 0, SILENCE_BYTES)
        check(written == SILENCE_BYTES && sound.state == AudioTrack.STATE_INITIALIZED) {
            "无法初始化耳机媒体控制，请重试"
        }
        sound.play()
        // Only 100 ms of zero PCM, never a continuous keep-alive or synthetic progress clock.
        handler.postDelayed({ if (track === sound) close() }, RELEASE_DELAY)
    }

    fun close() {
        track?.release()
        track = null
        handler.removeCallbacksAndMessages(null)
    }

    private companion object {
        const val SAMPLE_RATE = 8000
        const val SILENCE_BYTES = 1600
        const val RELEASE_DELAY = 250L
    }
}
