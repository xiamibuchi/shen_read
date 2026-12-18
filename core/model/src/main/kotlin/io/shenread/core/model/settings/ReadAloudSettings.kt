package io.shenread.core.model.settings

/** Engine package and voice name are stable Android identifiers, not display labels. */
data class ReadAloudSettings(val engine: String = "", val voice: String = "", val rate: Float = 1f) {
    fun normalized(): ReadAloudSettings = copy(rate = if (rate.isFinite()) rate.coerceIn(MIN_RATE, MAX_RATE) else 1f)

    companion object {
        const val MIN_RATE = 0.5f
        const val MAX_RATE = 3f
    }
}
