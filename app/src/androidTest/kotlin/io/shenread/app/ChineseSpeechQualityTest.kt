@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.aloud.openSystemTts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** Real installed speech engine only. PCM measurements do not replace a human listening score. */
class ChineseSpeechQualityTest {
    @Test fun synthesizeChineseCorpusAtTwoRatesAndKeepAuditableAudioSamples() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = requireNotNull(InstrumentationRegistry.getArguments().getString("ttsEngine"))
        require(!engine.contains("test")) { "A real Chinese voice engine must be selected explicitly" }
        val root = File(context.getExternalFilesDir(null), "chinese-speech-quality").apply { mkdirs() }
        val initializationStarted = SystemClock.elapsedRealtime()
        val tts = withTimeout(60_000) { openSystemTts(context, engine) }
        val report = JSONObject().put("engine", engine).put("device", android.os.Build.MODEL)
            .put("initializationMs", SystemClock.elapsedRealtime() - initializationStarted)
        val samples = JSONArray()
        try {
            assertTrue(tts.setLanguage(Locale.CHINA) >= TextToSpeech.LANG_AVAILABLE)
            val voice = requireNotNull(tts.voice)
            assertFalse("Use a fully offline voice for reproducible samples", voice.isNetworkConnectionRequired)
            report.put("voice", voice.name).put("locale", voice.locale.toLanguageTag())
                .put("androidQuality", voice.quality).put("networkRequired", voice.isNetworkConnectionRequired)
            val corpus = linkedMapOf(
                "paragraph" to "清晨，阳光穿过窗帘，落在书页上。我打开神羊阅读，继续昨天没有读完的文章。",
                "numbers" to "今天是二零二六年十一月二十一日，下午三点十五分。订单金额一百零二点五元，折扣百分之二十。",
                "numeric-input" to "今天是2026年11月21日，下午15点15分。订单金额102.50元，折扣20%。",
                "polyphones" to "重庆的银行行长喜欢听音乐。长大以后，他重新来到这座城市，觉得这里的生活很快乐。",
                "mixed" to "这篇文章介绍 Android 和 RSS。图片已经保存到本地，网络断开以后，也能继续阅读。",
            )
            for ((name, text) in corpus) {
                samples.put(synthesize(tts, root, name, text, 1f))
            }
            samples.put(synthesize(tts, root, "paragraph-fast", corpus.getValue("paragraph"), 1.4f))
            val ordinary = samples.getJSONObject(0).getDouble("audioSeconds")
            val fast = samples.getJSONObject(samples.length() - 1).getDouble("audioSeconds")
            assertTrue("Faster speech rate must shorten speech", fast < ordinary * .95)
        } finally {
            report.put("samples", samples)
            File(root, "report.json").writeText(report.toString(2))
            tts.stop()
            tts.shutdown()
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            automation.executeShellCommand("mkdir -p /data/local/tmp/shenread-chinese-speech-quality").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { input -> input.readBytes() }
            }
            root.listFiles().orEmpty().forEach { file ->
                automation.executeShellCommand(
                    "cp ${file.absolutePath} /data/local/tmp/shenread-chinese-speech-quality/${file.name}",
                ).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { input -> input.readBytes() } }
            }
        }
    }

    private suspend fun synthesize(
        tts: TextToSpeech,
        root: File,
        name: String,
        text: String,
        rate: Float,
    ): JSONObject {
        assertEquals(TextToSpeech.SUCCESS, tts.setSpeechRate(rate))
        val completed = CompletableDeferred<Unit>()
        val begin = SystemClock.elapsedRealtime()
        val firstAudio = AtomicLong(-1)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onAudioAvailable(utteranceId: String?, audio: ByteArray?) {
                if (audio != null &&
                    audio.isNotEmpty()
                ) {
                    firstAudio.compareAndSet(-1, SystemClock.elapsedRealtime() - begin)
                }
            }
            override fun onDone(utteranceId: String?) {
                completed.complete(Unit)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                completed.completeExceptionally(IllegalStateException("Real engine failed: $name"))
            }
        })
        val file = File(root, "$name.wav")
        assertEquals(TextToSpeech.SUCCESS, tts.synthesizeToFile(text, Bundle(), file, name))
        withTimeout(180_000) { completed.await() }
        val elapsed = SystemClock.elapsedRealtime() - begin
        val pcm = WavSignal.inspect(file)
        assertTrue("Real voice must produce non-silent PCM", pcm.getDouble("rmsDbfs") > -50)
        assertTrue("Clipping must remain rare", pcm.getDouble("clippedFraction") < .005)
        assertTrue(pcm.getDouble("audioSeconds") > 1)
        assertTrue(pcm.getInt("sampleRate") >= 16_000)
        assertTrue("Audio callbacks must arrive", firstAudio.get() >= 0)
        File(root, "$name.txt").writeText(text)
        return pcm.put("name", name).put("text", text).put("rate", rate)
            .put("firstPcmMs", firstAudio.get()).put("synthesisMs", elapsed)
            .put("realTimeFactor", elapsed / (pcm.getDouble("audioSeconds") * 1000))
    }
}

private object WavSignal {
    fun inspect(file: File): JSONObject {
        val bytes = file.readBytes()
        val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        require(String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE")
        var offset = 12
        var rate = 0
        var channels = 0
        var frames = ShortArray(0)
        while (offset + 8 <= bytes.size) {
            val chunk = String(bytes, offset, 4)
            val length = buffer.getInt(offset + 4)
            require(length >= 0 && offset.toLong() + 8 + length <= bytes.size)
            if (chunk == "fmt ") {
                require(buffer.getShort(offset + 8).toInt() == 1)
                channels = buffer.getShort(offset + 10).toInt()
                rate = buffer.getInt(offset + 12)
                require(buffer.getShort(offset + 22).toInt() == 16)
            }
            if (chunk == "data") frames = ShortArray(length / 2) { buffer.getShort(offset + 8 + it * 2) }
            offset += 8 + length + length % 2
        }
        require(rate > 0 && channels > 0 && frames.isNotEmpty())
        val energy = frames.sumOf { (it.toDouble() / 32768).let { value -> value * value } } / frames.size
        return JSONObject().put("sampleRate", rate).put("channels", channels).put("sampleCount", frames.size)
            .put("audioSeconds", frames.size.toDouble() / rate / channels)
            .put("rmsDbfs", 10 * kotlin.math.log10(energy.coerceAtLeast(1e-12)))
            .put("clippedFraction", frames.count { kotlin.math.abs(it.toInt()) >= 32760 }.toDouble() / frames.size)
            .put("nearSilentFraction", frames.count { kotlin.math.abs(it.toInt()) < 100 }.toDouble() / frames.size)
    }
}
