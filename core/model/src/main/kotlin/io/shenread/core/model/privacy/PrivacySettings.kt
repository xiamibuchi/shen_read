package io.shenread.core.model.privacy

/** How long a successful private-content unlock remains valid. */
enum class PrivacyUnlockValidity {
    EACH_TIME,
    AFTER_BACKGROUND,
}

data class PrivacySettings(
    val passwordConfigured: Boolean = false,
    val biometricEnabled: Boolean = false,
    val validity: PrivacyUnlockValidity = PrivacyUnlockValidity.AFTER_BACKGROUND,
    val gracePeriodMs: Long = DEFAULT_GRACE_PERIOD_MS,
) {
    companion object {
        const val DEFAULT_GRACE_PERIOD_MS = 30_000L
        val GRACE_PERIODS_MS = listOf(0L, 15_000L, 30_000L, 60_000L, 300_000L)
    }
}
