package io.shenread.feature.bookshelf.downloads

import io.shenread.sync.work.DownloadState
import kotlin.math.ceil

internal fun downloadTransferLabel(
    state: DownloadState,
    metrics: DownloadTransferMetrics?,
    chapterCache: Boolean,
): String? = when (state) {
    DownloadState.RUNNING -> {
        val speed = metrics?.bytesPerSecond?.let {
            if (it > 0 && it < 1) "<1 B/s" else "${formatDownloadBytes(it.toLong())}/s"
        } ?: "测速中…"
        val remaining = metrics?.remainingSeconds?.let(::formatDownloadRemaining)
            ?: if (metrics?.totalKnown == false) "未知" else "估算中…"
        if (chapterCache) "缓存速度：$speed · 本轮剩余：$remaining" else "下载速度：$speed · 剩余：$remaining"
    }

    DownloadState.PAUSED -> "速度：— · 剩余时间：已暂停"

    DownloadState.WAITING -> "速度：— · 剩余时间：等待下载"

    else -> null
}

internal fun formatDownloadRemaining(seconds: Long): String {
    if (seconds < SECONDS_PER_MINUTE) return "约 ${seconds.coerceAtLeast(1)} 秒"
    val minutes = ceil(seconds / SECONDS_PER_MINUTE.toDouble()).toLong()
    if (minutes < MINUTES_PER_HOUR) return "约 $minutes 分钟"
    val hours = minutes / MINUTES_PER_HOUR
    val rest = minutes % MINUTES_PER_HOUR
    return if (rest == 0L) "约 $hours 小时" else "约 $hours 小时 $rest 分"
}

private const val SECONDS_PER_MINUTE = 60L
private const val MINUTES_PER_HOUR = 60L
