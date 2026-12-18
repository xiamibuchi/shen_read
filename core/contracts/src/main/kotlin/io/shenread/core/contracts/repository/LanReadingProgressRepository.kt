package io.shenread.core.contracts.repository

import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.flow.Flow

/** Each Android library explicitly links an original publication. Received events are candidates only. */
interface LanReadingProgressRepository {
    suspend fun books(): List<LanProgressBook>
    suspend fun links(deviceId: String? = null): List<LanProgressLink>
    fun observeLinks(): Flow<List<LanProgressLink>>
    fun observePositionChanges(localBookId: String): Flow<Unit>
    suspend fun associate(deviceId: String, localBookId: String, remote: LanProgressBook): LanProgressLink
    suspend fun enable(deviceId: String, localBookId: String, enabled: Boolean): LanProgressLink
    suspend fun snapshot(deviceId: String, localBookId: String): LanProgressSnapshot
    suspend fun receive(deviceId: String, localBookId: String, snapshot: LanProgressSnapshot): LanProgressSnapshot
    suspend fun choose(
        deviceId: String,
        localBookId: String,
        eventId: String,
        expectedHeads: Set<String>,
        expectedPosition: ReadingLocator?,
    ): ReadingLocator
    suspend fun report(deviceId: String, localBookId: String, message: String)
}

data class LanProgressBook(
    val id: String,
    val title: String,
    val format: String,
    val originalHash: String,
    val revision: String,
)
data class LanProgressLink(
    val deviceId: String,
    val localBookId: String,
    val localTitle: String,
    val remote: LanProgressBook,
    val enabled: Boolean = false,
    val lastSyncedAt: Long? = null,
    val message: String = "关联已保存，阅读位置同步默认关闭",
)
data class LanProgressSnapshot(
    val book: LanProgressBook,
    val current: ReadingLocator?,
    val heads: List<ProgressEvent>,
    val history: List<ProgressEvent>,
)
