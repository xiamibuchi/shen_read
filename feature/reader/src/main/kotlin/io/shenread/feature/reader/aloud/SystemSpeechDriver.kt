package io.shenread.feature.reader.aloud

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.shenread.core.data.aloud.openSystemTts
import io.shenread.core.model.settings.ReadAloudSettings
import java.util.Locale

internal class SystemSpeechDriver(private val tts: TextToSpeech, events: SpeechEvents) : SpeechDriver {
    override val maxInput: Int = minOf(TextToSpeech.getMaxSpeechInputLength(), INPUT_LIMIT)

    init {
        tts.setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                utteranceId?.let(events::done)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                utteranceId?.let { events.error(it, "语音引擎已停止，请点继续朗读或切换音色") }
            }
            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                utteranceId?.let { events.range(it, start, end) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                utteranceId?.let { events.error(it, "朗读失败，请检查语音引擎或切换音色后重试") }
            }
        })
    }

    override fun speak(text: String, id: String): Boolean = runCatching {
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) ==
            TextToSpeech.SUCCESS
    }.getOrDefault(false)
    override fun stop() {
        runCatching { tts.stop() }
    }
    override fun close() {
        runCatching { tts.stop() }
        runCatching { tts.shutdown() }
    }

    companion object {
        private const val INPUT_LIMIT = 2000

        @Suppress("TooGenericExceptionCaught") // External engine failures still have to release the TTS connection.
        suspend fun create(context: Context, settings: ReadAloudSettings, events: SpeechEvents): SpeechDriver {
            val tts = openSystemTts(context, settings.engine)
            try {
                if (settings.engine.isNotBlank()) {
                    require(tts.defaultEngine == settings.engine || tts.engines.any { it.name == settings.engine }) {
                        "所选语音引擎已卸载，请重新选择"
                    }
                }
                if (settings.voice.isNotBlank()) {
                    val voice = tts.voices?.firstOrNull { it.name == settings.voice }
                    requireNotNull(voice) { "所选音色不可用，请重新选择或安装语音包" }
                    check(tts.setVoice(voice) == TextToSpeech.SUCCESS) { "语音引擎无法使用所选音色" }
                } else {
                    val result = tts.setLanguage(Locale.CHINA)
                    check(result >= TextToSpeech.LANG_AVAILABLE) { "语音引擎缺少中文语音，请安装中文语音包或选择其他音色" }
                }
                check(tts.setSpeechRate(settings.normalized().rate) == TextToSpeech.SUCCESS) { "语音引擎无法设置语速" }
                return SystemSpeechDriver(tts, events)
            } catch (error: Exception) {
                runCatching { tts.shutdown() }
                throw error
            }
        }
    }
}
