package io.shenread.core.model.book

/** The clock describes acknowledged reading actions, never wall-clock ordering. */
data class ProgressEvent(
    val bookKey: String,
    val deviceId: String,
    val deviceName: String,
    val clock: Map<String, Long>,
    val locator: ReadingLocator,
    val recordedAt: Long,
    val sessionId: String? = null,
    val sessionStartedAt: Long? = null,
    val sessionEndedAt: Long? = null,
    val sessionDurationMs: Long? = null,
    val sessionStatus: String? = null,
) {
    val id: String get() = deviceId + ":" + clock.getValue(deviceId)
    val isSessionEvent: Boolean get() = sessionId != null
}

object ProgressClocks {
    fun dominates(a: Map<String, Long>, b: Map<String, Long>): Boolean =
        b.all { (device, value) -> (a[device] ?: 0) >= value } && a != b

    fun merge(clocks: List<Map<String, Long>>): Map<String, Long> = buildMap {
        clocks.forEach { clock -> clock.forEach { (device, value) -> put(device, maxOf(get(device) ?: 0, value)) } }
    }

    fun heads(events: List<ProgressEvent>): List<ProgressEvent> {
        require(events.groupBy { it.id }.values.all { versions -> versions.distinct().size == 1 }) {
            "远端同一进度版本包含不同内容"
        }
        return events.distinctBy { it.id }.filter { candidate ->
            events.none { other -> dominates(other.clock, candidate.clock) }
        }.sortedBy { it.id }
    }
}

data class ProgressSyncBook(
    val bookId: BookId,
    val title: String,
    val pendingUpload: Boolean,
    val choices: List<ProgressEvent>,
    val needsChoice: Boolean,
    val history: List<ProgressEvent> = emptyList(),
    val current: ReadingLocator? = null,
) {
    val conflict: Boolean get() = choices.size > 1
}

enum class ProgressSyncProvider(val title: String) {
    WEBDAV("WebDAV"),
    ONEDRIVE("OneDrive"),
    GOOGLE_DRIVE("Google Drive"),
    DROPBOX("Dropbox"),
}

data class ProgressSyncSettings(
    val endpoint: String = "",
    val username: String = "",
    val deviceName: String = "",
    val enabled: Boolean = false,
    val hasPassword: Boolean = false,
    val allowLocalHttp: Boolean = false,
    val provider: ProgressSyncProvider = ProgressSyncProvider.WEBDAV,
    val accountLabel: String = "",
    val connected: Boolean = false,
    val accountFingerprint: String = "",
    val authorizationConfigured: Boolean = true,
)

data class ProgressSyncStatus(
    val running: Boolean = false,
    val message: String = "尚未启用阅读进度同步",
    val lastSuccess: Long? = null,
)
