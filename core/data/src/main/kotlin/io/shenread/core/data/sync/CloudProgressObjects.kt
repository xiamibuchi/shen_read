package io.shenread.core.data.sync

import io.shenread.core.model.book.ProgressClocks
import io.shenread.core.model.book.ProgressEvent

internal data class CloudObject(val name: String, val id: String)
internal data class CloudOperationName(val device: String, val counter: Long, val digest: String)

/** Immutable objects remove dependence on provider-specific conditional-create behavior. */
internal object CloudProgressObjects {
    private val pattern =
        Regex("([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})_([1-9][0-9]{0,18})_([a-f0-9]{64})[.]json")
    const val KEEP_OPERATIONS = 2
    fun name(event: ProgressEvent): String = event.bookKey + "_" + event.deviceId + "_" +
        event.clock.getValue(event.deviceId) + "_" + syncHash(ProgressWire.encode(event)) + ".json"
    fun parse(bookKey: String, name: String): CloudOperationName? {
        if (!name.startsWith(bookKey + "_")) return null
        val match = pattern.matchEntire(name.removePrefix(bookKey + "_")) ?: return null
        val counter = match.groupValues[2].toLongOrNull()?.takeIf { it < Long.MAX_VALUE } ?: return null
        return CloudOperationName(match.groupValues[1], counter, match.groupValues[3])
    }
    fun latest(bookKey: String, objects: List<CloudObject>): List<CloudObject> {
        val valid = objects.mapNotNull { value -> parse(bookKey, value.name)?.let { value to it } }
        val devices = valid.groupBy { it.second.device }
        require(devices.size <= ProgressWire.MAX_DEVICES) { "云盘同步设备数量超过上限" }
        return devices.values.map { versions ->
            val counter = versions.maxOf { it.second.counter }
            val latest = versions.filter { it.second.counter == counter }
            require(latest.map { it.second.digest }.distinct().size == 1) { "云盘同一设备版本包含不同内容，请检查设备身份" }
            latest.minBy { it.first.id }.first
        }
    }
    fun decode(bookKey: String, value: CloudObject, text: String): ProgressEvent {
        val name = requireNotNull(parse(bookKey, value.name))
        require(syncHash(text) == name.digest) { "云盘阅读进度摘要不匹配" }
        val event = ProgressWire.decode(text)
        require(
            event.bookKey == bookKey && event.deviceId == name.device &&
                event.clock[event.deviceId] == name.counter,
        ) { "云盘阅读进度与文件名不匹配" }
        return event
    }
    fun obsolete(bookKey: String, event: ProgressEvent, objects: List<CloudObject>): List<CloudObject> {
        val own = objects.mapNotNull { value -> parse(bookKey, value.name)?.let { value to it } }
            .filter { it.second.device == event.deviceId && it.second.counter <= event.clock.getValue(event.deviceId) }
        val keep = own.map { it.second.counter }.distinct().sortedDescending().take(KEEP_OPERATIONS).toSet()
        return own.filter { it.second.counter !in keep }.map { it.first }
    }
    fun checkPrevious(event: ProgressEvent, previous: ProgressEvent?) {
        require(previous == null || previous == event || ProgressClocks.dominates(event.clock, previous.clock)) {
            "云盘设备版本与本机不一致，请重新获取进度后处理冲突"
        }
    }
}

internal interface CloudObjectApi {
    suspend fun list(
        account: CloudCredentials,
        bookKey: String,
        collection: CloudCollection = CloudCollection.PROGRESS,
    ): List<CloudObject>
    suspend fun read(account: CloudCredentials, value: CloudObject, limit: Int = ProgressWire.MAX_BYTES): String
    suspend fun create(
        account: CloudCredentials,
        bookKey: String,
        name: String,
        text: String,
        collection: CloudCollection = CloudCollection.PROGRESS,
    )
    suspend fun delete(account: CloudCredentials, value: CloudObject)
}

internal enum class CloudCollection {
    PROGRESS,
    SOURCES,
    CONTENT,
    ;

    fun folder(key: String): String = when (this) {
        SOURCES -> SOURCE_FOLDER
        CONTENT -> CONTENT_FOLDER
        PROGRESS -> key
    }
    fun prefix(key: String): String = folder(key) + "_"
    companion object {
        const val SOURCE_FOLDER = "shenread-source-backups-v1"
        const val CONTENT_FOLDER = "shenread-content-state-v1"
    }
}
