package io.shenread.core.data.source

import io.shenread.engine.js.JsBridge

/** Value-only helpers remain available while jsLib initializes with the restricted page API. */
internal open class PageScriptUtilities {
    private val helpers = JsBridge()

    fun md5Encode(value: String): String = helpers.md5Encode(value)
    fun md5Encode16(value: String): String = helpers.md5Encode16(value)

    @JvmOverloads
    fun strToBytes(value: String, charset: String = "UTF-8"): ByteArray = helpers.strToBytes(value, charset)

    @JvmOverloads
    fun bytesToStr(value: ByteArray, charset: String = "UTF-8"): String = helpers.bytesToStr(value, charset)

    @JvmOverloads
    fun base64Encode(value: String, flags: Int = 0): String = helpers.base64Encode(value, flags)

    @JvmOverloads
    fun base64Decode(value: String?, charset: String = "UTF-8"): String = helpers.base64Decode(value, charset)
    fun base64Decode(value: String, flags: Int): String = helpers.base64Decode(value, flags)

    @JvmOverloads
    fun base64DecodeToByteArray(value: String?, flags: Int = 0): ByteArray? =
        helpers.base64DecodeToByteArray(value, flags)
    fun hexEncodeToString(value: String): String = helpers.hexEncodeToString(value)
    fun hexDecodeToByteArray(value: String): ByteArray? = helpers.hexDecodeToByteArray(value)
    fun hexDecodeToString(value: String): String? = helpers.hexDecodeToString(value)

    @JvmOverloads
    fun encodeURI(value: String, charset: String = "UTF-8"): String = helpers.encodeURI(value, charset)

    @JvmOverloads
    fun htmlFormat(value: String, redirectUrl: String = ""): String = helpers.htmlFormat(value, redirectUrl)
    fun timeFormat(time: Long): String = helpers.timeFormat(time)
    fun timeFormatUTC(time: Long, format: String, offset: Int): String = helpers.timeFormatUTC(time, format, offset)
    fun toNumChapter(value: String?): String? = helpers.toNumChapter(value)
    fun chineseNumToInt(value: String): Int = helpers.chineseNumToInt(value)
    fun randomUUID(): String = helpers.randomUUID()
}
