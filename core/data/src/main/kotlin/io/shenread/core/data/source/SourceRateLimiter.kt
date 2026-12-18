package io.shenread.core.data.source

import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * 书源级请求限速。
 *
 * 书源的 `concurrentRate` 有两种写法：
 * - `500ms` / `1s` —— 两次请求的最小间隔
 * - `2/1000ms` —— 每 1000ms 最多 2 次
 *
 * 两种都归一到「最小间隔 = 周期 / 次数」，实现上只需保证同一书源相邻请求的间隔。
 * 不做限速的后果：批量搜索时几十个并发打到同一站点，直接被封 IP。
 *
 * 注意这是**进程内**限速，重启即失效 —— 对个人使用足够，且不会因为
 * 持久化状态出现「上次的锁还没过期」这种怪现象。
 */
@javax.inject.Singleton
class SourceRateLimiter @javax.inject.Inject constructor() {

    /** 每个书源上次请求结束的时间戳。 */
    private val lastRequestAt = ConcurrentHashMap<String, Long>()

    /**
     * 等到可以发请求。返回实际等待的毫秒数（便于测试与日志）。
     */
    suspend fun acquire(sourceUrl: String, concurrentRate: String?): Long {
        val interval = parseIntervalMillis(SourceScriptState.rate(sourceUrl, concurrentRate)) ?: return 0
        if (interval <= 0) return 0

        val now = System.currentTimeMillis()
        val last = lastRequestAt[sourceUrl]
        val elapsed = if (last == null) Long.MAX_VALUE else now - last
        val wait = (interval - elapsed).coerceAtLeast(0)
        if (wait > 0) delay(wait)
        lastRequestAt[sourceUrl] = System.currentTimeMillis()
        return wait
    }

    fun reset() = lastRequestAt.clear()
}

/**
 * 解析 `concurrentRate` 为最小间隔毫秒数。
 *
 * 无法识别时返回 null（不限速）—— 宁可慢一点也不要因为解析失败把源全卡住。
 */
internal fun parseIntervalMillis(concurrentRate: String?): Long? {
    val text = concurrentRate?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        ?: return null

    // 形如 2/1000ms：次数/周期
    val ratio = Regex("""^(\d+)\s*/\s*(\d+)\s*(ms|s|m)?$""").find(text)
    if (ratio != null) {
        val times = ratio.groupValues[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
        val period = ratio.groupValues[2].toLongOrNull() ?: return null
        val unit = ratio.groupValues[3].ifEmpty { "ms" }
        return unitToMillis(period, unit) / times
    }

    // 形如 500ms / 1s / 1m
    val single = Regex("""^(\d+)\s*(ms|s|m)$""").find(text) ?: return null
    val value = single.groupValues[1].toLongOrNull() ?: return null
    return unitToMillis(value, single.groupValues[2])
}

private const val MILLIS_PER_SECOND = 1000L
private const val MILLIS_PER_MINUTE = 60_000L

private fun unitToMillis(value: Long, unit: String): Long = when (unit) {
    "ms" -> value
    "s" -> value * MILLIS_PER_SECOND
    "m" -> value * MILLIS_PER_MINUTE
    else -> value
}
