package io.shenread.core.data.sync

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ReadingLocator

/** Explicit wire keys and bounded clocks. A different payload at the same causal identity is corruption. */
internal object ProgressWire {
    const val MAX_BYTES = 128 * 1024
    const val MAX_DEVICES = 64
    const val MAX_DEVICE_NAME = 80
    private const val MAX_REVISION = 2048
    private const val MAX_RESOURCE = 80
    private val gson = Gson()
    private val uuid = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
    fun encode(event: ProgressEvent): String = JsonObject().apply {
        addProperty("format", "shenread-progress")
        addProperty("version", 1)
        addProperty("bookKey", event.bookKey)
        addProperty("deviceId", event.deviceId)
        addProperty("deviceName", event.deviceName)
        addProperty("recordedAt", event.recordedAt)
        add("clock", JsonParser.parseString(clock(event.clock)))
        add("locator", gson.toJsonTree(event.locator))
        event.sessionId?.let {
            addProperty("sessionId", it)
            addProperty("sessionStartedAt", event.sessionStartedAt)
            addProperty("sessionEndedAt", event.sessionEndedAt)
            addProperty("sessionDurationMs", event.sessionDurationMs)
            addProperty("sessionStatus", event.sessionStatus)
        }
    }.toString().also { require(it.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "阅读进度数据过大" } }

    fun decode(text: String): ProgressEvent {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "远端阅读进度数据过大" }
        val json = JsonParser.parseString(text).asJsonObject
        require(json["format"].asString == "shenread-progress" && json["version"].asInt == 1) { "远端阅读进度版本不支持" }
        val device = json["deviceId"].asString
        val book = json["bookKey"].asString
        val name = json["deviceName"].asString
        val clock = decodeClock(json["clock"].toString())
        require(
            device.matches(uuid) && book.matches(Regex("[a-f0-9]{64}")) &&
                name.length <= MAX_DEVICE_NAME && device in clock,
        ) {
            "远端阅读进度标识无效"
        }
        val locator = gson.fromJson(json["locator"], ReadingLocator::class.java)
        require(
            locator.revision.length <= MAX_REVISION && locator.resource.length <= MAX_RESOURCE &&
                locator.offset >= 0 && locator.chapterIndex >= 0 && (locator.offsetInChapter ?: 0) >= 0 &&
                (locator.epub?.progression ?: 0.0) in 0.0..1.0,
        ) { "远端阅读位置无效" }
        return ProgressEvent(
            book,
            device,
            name,
            clock,
            locator,
            json["recordedAt"].asLong,
            json.string("sessionId"),
            json.long("sessionStartedAt"),
            json.long("sessionEndedAt"),
            json.long("sessionDurationMs"),
            json.string("sessionStatus"),
        )
    }

    fun clock(value: Map<String, Long>): String = JsonObject().apply {
        value.toSortedMap().forEach { (device, counter) -> addProperty(device, counter) }
    }.toString()
    fun decodeClock(value: String): Map<String, Long> = JsonParser.parseString(value).asJsonObject.entrySet()
        .associate { entry ->
            require(entry.value.isJsonPrimitive && entry.value.asJsonPrimitive.isNumber) { "阅读进度版本必须为整数" }
            entry.key to requireNotNull(entry.value.toString().toLongOrNull()) { "阅读进度版本必须为整数" }
        }.also { clock ->
            require(
                clock.size <= MAX_DEVICES &&
                    clock.all { (device, counter) -> device.matches(uuid) && counter in 1 until Long.MAX_VALUE },
            ) {
                "阅读进度版本向量无效或设备数量超过 64 台"
            }
        }
    fun events(text: String): List<ProgressEvent> =
        JsonParser.parseString(text).asJsonArray.map { decode(it.toString()) }
    fun events(value: List<ProgressEvent>): String = "[" + value.joinToString(",", transform = ::encode) + "]"

    private fun JsonObject.string(key: String): String? = get(key)?.takeUnless { it.isJsonNull }?.asString
    private fun JsonObject.long(key: String): Long? = get(key)?.takeUnless { it.isJsonNull }?.asLong
}
