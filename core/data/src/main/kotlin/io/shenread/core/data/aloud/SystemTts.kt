package io.shenread.core.data.aloud

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun openSystemTts(context: Context, engine: String): TextToSpeech =
    suspendCancellableCoroutine { continuation ->
        var instance: TextToSpeech? = null
        val callback = TextToSpeech.OnInitListener { status ->
            // Some engines invoke failure during construction; wait until instance has been assigned.
            Handler(Looper.getMainLooper()).post {
                val tts = instance
                if (!continuation.isActive) {
                    tts?.shutdown()
                } else if (status == TextToSpeech.SUCCESS && tts != null) {
                    continuation.resume(tts)
                } else {
                    tts?.shutdown()
                    continuation.resumeWithException(IllegalStateException("语音引擎初始化失败，请安装或检查系统 TTS 引擎"))
                }
            }
        }
        instance = if (engine.isBlank()) TextToSpeech(context, callback) else TextToSpeech(context, callback, engine)
        continuation.invokeOnCancellation { Handler(Looper.getMainLooper()).post { instance?.shutdown() } }
    }
