package io.shenread.feature.reader.aloud

import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import io.shenread.core.data.aloud.SystemVoiceCatalog
import io.shenread.core.model.settings.ReadAloudSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Test

class SystemSpeechTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val engine get() = instrumentation.context.packageName

    @Test fun discoversInstalledEngineAndItsVoiceIdentifiers() = runBlocking {
        withContext(Dispatchers.Main) {
            val catalog = SystemVoiceCatalog(context)
            assertThat(catalog.engines().map { it.id }).contains(engine)
            val voices = catalog.voices(engine)
            assertThat(voices.map { it.id }).containsAtLeast("fixture.zh", "fixture.en")
            assertThat(voices.map { it.id }).containsNoDuplicates()
            assertThat(voices.first { it.id == "fixture.zh" }.label).contains("本地语音")
        }
    }

    @Test fun selectedVoiceAndSpeedProduceRealFrameworkCallbacks() = runBlocking {
        withContext(Dispatchers.Main) {
            val messages = Channel<String>(Channel.UNLIMITED)
            val driver = SystemSpeechDriver.create(
                context,
                ReadAloudSettings(engine, "fixture.zh", 1.4f),
                object : SpeechEvents {
                    override fun done(id: String) {
                        messages.trySend("done:$id")
                    }
                    override fun range(id: String, start: Int, end: Int) {
                        messages.trySend("range:$id")
                    }
                    override fun error(id: String, message: String) {
                        messages.trySend("error:$message")
                    }
                },
            )
            try {
                assertThat(driver.speak("测试。", "sample")).isTrue()
                var range = false
                withTimeout(10_000) {
                    while (true) {
                        val event = messages.receive()
                        assertThat(event.startsWith("error:")).isFalse()
                        if (event.startsWith("range:")) range = true
                        if (event == "done:sample") break
                    }
                }
                assertThat(range).isTrue()
                driver.stop()
                assertThat(driver.speak("继续。", "resumed")).isTrue()
                withTimeout(10_000) { while (messages.receive() != "done:resumed") Unit }
            } finally {
                driver.close()
            }
        }
    }

    @Test fun missingVoiceFailsExplicitlyInsteadOfChoosingAnotherVoice() = runBlocking {
        withContext(Dispatchers.Main) {
            val events = object : SpeechEvents {
                override fun done(id: String) = Unit
                override fun range(id: String, start: Int, end: Int) = Unit
                override fun error(id: String, message: String) = Unit
            }
            val result = runCatching {
                SystemSpeechDriver.create(context, ReadAloudSettings(engine, "removed.voice"), events)
            }
            assertThat(result.exceptionOrNull()?.message).contains("音色不可用")
        }
    }
}
