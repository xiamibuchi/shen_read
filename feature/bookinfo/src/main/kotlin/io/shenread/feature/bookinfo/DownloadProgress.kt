package io.shenread.feature.bookinfo

/** 图书详情页显示的缓存进度。 */
data class DownloadProgress(
    val completed: Int,
    val total: Int,
    val failed: Int,
    val isRunning: Boolean,
    val isFinished: Boolean,
    val isCancelled: Boolean = false,
    val isFailed: Boolean = false,
    val isPaused: Boolean = false,
) {
    val fraction: Float get() = if (total == 0) 0f else completed.toFloat() / total
}
