package io.shenread.core.model.source

/** Background checks never overwrite source rules before their import preview is confirmed. */
data class SourceSubscriptionAutoSettings(
    val enabled: Boolean = false,
    val intervalHours: Long = 24,
    val wifiOnly: Boolean = true,
) {
    companion object {
        val intervals = listOf(6L, 12L, 24L, 72L)
    }
}
