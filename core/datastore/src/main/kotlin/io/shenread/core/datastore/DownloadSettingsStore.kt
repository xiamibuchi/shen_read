package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.downloadDataStore by preferencesDataStore(name = "download_settings")

/**
 * 下载设置。
 *
 * 并发数的取值参考旧版阅读器：默认 **32**，设置界面允许 1~999。
 * 这里把上限收到 [MAX_CONCURRENCY]（32）：
 * - 手机上 32 路并发已经能跑满带宽，再高只会加重站点风控
 * - 书源自带的 `concurrentRate` 限速会在数据层排队，并发偏高时收益递减
 *
 * 默认值取 [DEFAULT_CONCURRENCY]（8）而不是 32：
 * 移动网络下几十路同时请求很容易被站点判为爬虫；
 * 8 路相对串行仍有约 8 倍提速，是速度与风险的折中。
 *
 * 下限 1 表示**不并发**（串行），保留这个选项是因为
 * 少数源对请求频率极其敏感，串行反而是唯一能跑通的方式。
 */
@Singleton
class DownloadSettingsStore @Inject constructor(@ApplicationContext private val context: Context) {

    val concurrency: Flow<Int> = context.downloadDataStore.data.map { prefs ->
        (prefs[KEY_CONCURRENCY] ?: DEFAULT_CONCURRENCY).coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
    }

    /** 全局下载带宽上限，0 表示不限速；单位为字节／秒。 */
    val speedLimitBytesPerSecond: Flow<Int> = context.downloadDataStore.data.map { prefs ->
        (prefs[KEY_SPEED_LIMIT] ?: DEFAULT_SPEED_LIMIT).coerceIn(MIN_SPEED_LIMIT, MAX_SPEED_LIMIT)
    }

    suspend fun setConcurrency(value: Int) {
        context.downloadDataStore.edit { prefs ->
            prefs[KEY_CONCURRENCY] = value.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        }
    }

    suspend fun setSpeedLimitBytesPerSecond(value: Int) {
        context.downloadDataStore.edit { prefs ->
            prefs[KEY_SPEED_LIMIT] = value.coerceIn(MIN_SPEED_LIMIT, MAX_SPEED_LIMIT)
        }
    }

    companion object {
        private val KEY_CONCURRENCY = intPreferencesKey("download_concurrency")
        private val KEY_SPEED_LIMIT = intPreferencesKey("download_speed_limit")

        const val MIN_CONCURRENCY = 1

        /** 上限对齐旧版阅读器 的默认线程数（32）。 */
        const val MAX_CONCURRENCY = 32

        /** 默认 8：相比串行约 8 倍提速，同时对站点足够温和。 */
        const val DEFAULT_CONCURRENCY = 8

        const val MIN_SPEED_LIMIT = 0
        const val MAX_SPEED_LIMIT = 20 * 1024 * 1024
        const val DEFAULT_SPEED_LIMIT = 0
    }
}
