package io.shenread.core.data.aloud

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.speech.tts.TextToSpeech
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.withTimeout
import javax.inject.Inject

data class SpeechEngineOption(val id: String, val label: String)
data class SpeechVoiceOption(val id: String, val label: String)

class SystemVoiceCatalog @Inject constructor(@ApplicationContext private val context: Context) {
    fun engines(): List<SpeechEngineOption> = context.packageManager
        .queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), PackageManager.MATCH_DEFAULT_ONLY)
        .map {
            SpeechEngineOption(it.serviceInfo.packageName, it.serviceInfo.loadLabel(context.packageManager).toString())
        }
        .distinctBy { it.id }.sortedBy { it.label }

    suspend fun voices(engine: String): List<SpeechVoiceOption> = withTimeout(INIT_TIMEOUT) {
        require(engines().isNotEmpty()) { "系统未安装 TTS 引擎，请先安装支持中文的语音引擎" }
        require(engine.isBlank() || engines().any { it.id == engine }) { "所选语音引擎已卸载，请重新选择" }
        val tts = openSystemTts(context, engine)
        try {
            tts.voices.orEmpty().filterNot { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in it.features.orEmpty() }
                .filter { it.name.isNotBlank() }
                .distinctBy { it.name }
                .sortedWith(compareBy({ it.locale.language != "zh" }, { it.locale.toLanguageTag() }, { it.name }))
                .map { voice ->
                    val connection = if (voice.isNetworkConnectionRequired) "需联网" else "本地语音"
                    SpeechVoiceOption(
                        voice.name,
                        "${voice.locale.getDisplayName(java.util.Locale.CHINA)} · ${voice.name} · $connection",
                    )
                }
        } finally {
            tts.shutdown()
        }
    }

    private companion object {
        const val INIT_TIMEOUT = 15_000L
    }
}
