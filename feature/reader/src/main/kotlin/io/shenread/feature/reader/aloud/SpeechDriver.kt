package io.shenread.feature.reader.aloud

import io.shenread.core.model.settings.ReadAloudSettings

/** No Android dependencies: playback can be exercised with a deterministic speech engine. */
interface SpeechDriver {
    val maxInput: Int
    fun speak(text: String, id: String): Boolean
    fun stop()
    fun close()
}

interface SpeechEvents {
    fun done(id: String)
    fun range(id: String, start: Int, end: Int)
    fun error(id: String, message: String)
}

fun interface SpeechDriverFactory {
    suspend fun open(settings: ReadAloudSettings, events: SpeechEvents): SpeechDriver
}

interface ReadAloudPlatform {
    fun requestFocus(): Boolean
    fun abandonFocus()
    fun publish(state: ReadAloudState)
    fun finished()
}
