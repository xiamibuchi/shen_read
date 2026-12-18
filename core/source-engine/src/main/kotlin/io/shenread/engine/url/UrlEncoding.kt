package io.shenread.engine.url

/**
 * URL / 表单的百分号编码。
 *
 * 为什么不能交给 OkHttp：部分中文站点要求 query 用 **GBK** 编码
 * （书源里写 `"charset":"gbk"`），而 OkHttp 固定按 UTF-8 编码查询参数。
 * 因此这里自己实现，语义与旧实现一致：
 *
 * - 保留 `A-Za-z0-9-._~` 与 `!$%&()*+,/:;=?@[]^`{|}`
 * - 其余字节按指定 charset 取字节后 `%XX`
 * - 输入看起来已经编码过时直接返回（旧实现同样判断，避免二次编码）
 */
object UrlEncoding {

    private const val UNRESERVED =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    private const val EXTRA_ALLOWED = "!\$%&()*+,/:;=?@[]^`{|}"

    private fun isAllowed(c: Char): Boolean = c in UNRESERVED || c in EXTRA_ALLOWED

    /** `a=1&b=2` 形式的 query / form 编码，保留 `&` 与 `=`。 */
    fun encodeParams(params: String, charsetName: String?): String {
        if (params.isEmpty()) return params
        val charset = charsetOf(charsetName) ?: return params
        val sb = StringBuilder(params.length + params.length / 4)
        var i = 0
        while (i < params.length) {
            val c = params[i]
            when {
                c == '&' || c == '=' -> sb.append(c)
                isAllowed(c) -> sb.append(c)
                else -> appendPercent(sb, c.toString(), charset)
            }
            i++
        }
        return sb.toString()
    }

    /** 输入是否已含 `%XX`，用于避免二次编码。 */
    fun looksEncoded(value: String): Boolean {
        var i = 0
        while (i + 2 < value.length) {
            if (value[i] == '%' && value[i + 1].isHexDigit() && value[i + 2].isHexDigit()) return true
            i++
        }
        return false
    }

    /** 把单个值按 charset 编码（`k=v` 里的 v，或表单字段值）。 */
    fun encodeValue(value: String, charsetName: String?): String {
        val charset = charsetOf(charsetName) ?: return value
        val sb = StringBuilder(value.length)
        for (c in value) {
            if (isAllowed(c)) sb.append(c) else appendPercent(sb, c.toString(), charset)
        }
        return sb.toString()
    }

    private fun appendPercent(sb: StringBuilder, chunk: String, charset: java.nio.charset.Charset) {
        for (byte in chunk.toByteArray(charset)) {
            val v = byte.toInt() and 0xFF
            sb.append('%')
            sb.append(HEX[v shr HIGH_NIBBLE_SHIFT])
            sb.append(HEX[v and LOW_NIBBLE_MASK])
        }
    }

    /**
     * 解析 charset 参数。
     *
     * `"escape"` 是旧实现约定的特殊值：表示**不做任何编码**，返回 null 由调用方跳过。
     */
    private fun charsetOf(name: String?): java.nio.charset.Charset? = when {
        name.isNullOrBlank() -> Charsets.UTF_8
        name.equals("escape", ignoreCase = true) -> null
        else -> runCatching { java.nio.charset.Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    private const val HEX = "0123456789ABCDEF"
    private const val LOW_NIBBLE_MASK = 0x0F
    private const val HIGH_NIBBLE_SHIFT = 4

    private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
