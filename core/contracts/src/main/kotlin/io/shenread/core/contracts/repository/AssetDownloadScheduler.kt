package io.shenread.core.contracts.repository

/** Scheduler interruptions must preserve stored pause/cancel intent. */
interface AssetDownloadScheduler {
    fun schedule(id: Long, userInitiated: Boolean = true)
    fun cancel(id: Long)
}
