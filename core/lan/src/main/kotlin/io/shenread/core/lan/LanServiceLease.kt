package io.shenread.core.lan

/** Pure lifecycle gate: callbacks captured before stop/restart may not open another listener. */
internal class LanServiceLease {
    private var owner: String? = null
    private var version = 0L

    @Synchronized fun begin(value: String): Long {
        if (owner != value) {
            owner = value
            version++
        }
        return version
    }

    @Synchronized fun current(): Long? = version.takeIf { owner != null }

    @Synchronized fun accepts(generation: Long): Boolean = owner != null && version == generation

    @Synchronized fun stop(expectedOwner: String?): Boolean {
        if (expectedOwner != null && owner != expectedOwner) return false
        owner = null
        version++
        return true
    }
}
