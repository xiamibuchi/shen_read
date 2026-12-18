package io.shenread.engine.js

import io.shenread.engine.font.QueryTrueTypeFont
import kotlinx.coroutines.runBlocking

/**
 * 字体反混淆支持：`java.queryTTF` / `java.replaceFont`。
 *
 * 部分站点用自定义字体做「字形替换」—— 页面里是乱码，只有按字体的
 * glyph→unicode 映射还原才能读出正文。这是唯一能处理那类站点的办法。
 *
 * 输入形态与旧实现一致：URL / 本地路径 / base64 / 裸字节，自动判别。
 */
internal class FontSupport(private val host: HostServices) {

    private val cache = object : LinkedHashMap<String, QueryTrueTypeFont>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, QueryTrueTypeFont>?): Boolean =
            size > CACHE_LIMIT
    }

    /**
     * @param data URL / 文件路径 / base64 / ByteArray
     * @param useCache 按「输入内容的 SHA-256」缓存解析结果
     */
    fun load(data: Any?, useCache: Boolean = true): QueryTrueTypeFont? {
        val reference = data ?: return null

        val cacheKey = if (useCache) referenceHash(reference) else null
        cache[cacheKey]?.let { return it }

        val bytes = resolveBytes(reference) ?: return null
        val font = runCatching { QueryTrueTypeFont(bytes) }.getOrNull() ?: return null
        if (cacheKey != null) cache[cacheKey] = font
        return font
    }

    private fun resolveBytes(reference: Any): ByteArray? = when (reference) {
        is ByteArray -> reference

        // 注意：Rhino 把长 JS 字符串传进来时是 CharSequence（ConsString），
        // 不是 java.lang.String。只判 `is String` 会让 queryTTF 静默返回 null。
        is CharSequence -> resolveStringSource(reference.toString())

        // 兜底：Rhino 可能把字符串包成其它实现（ConsString / 包装对象），
        // 统一按文本处理；解析失败返回 null，不会误判。
        else -> resolveStringSource(reference.toString())
    }

    private fun resolveStringSource(value: String): ByteArray? = when {
        value.startsWith("http://", ignoreCase = true) ||
            value.startsWith("https://", ignoreCase = true) ->
            runCatching { runBlocking { host.fetchBytes(value) } }.getOrNull()

        // 显式字体后缀先当路径
        value.endsWith(".ttf", ignoreCase = true) || value.endsWith(".otf", ignoreCase = true) ->
            host.readFile(value)

        // base64 必须**先于**路径判断：base64 字母表含 '/'，
        // 用「含斜杠就是路径」会把它误判成文件（实测踩到的 bug）。
        isLikelyBase64(value) -> runCatching {
            java.util.Base64.getMimeDecoder().decode(value)
        }.getOrNull()

        looksLikePath(value) -> host.readFile(value)

        else -> runCatching { java.util.Base64.getMimeDecoder().decode(value) }.getOrNull()
    }

    private fun isLikelyBase64(value: String): Boolean {
        val compact = value.filterNot { it.isWhitespace() }
        if (compact.length < MIN_BASE64_LENGTH) return false
        if (!compact.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }) return false
        return compact.any { it == '+' || it == '/' || it == '=' } || compact.length % BASE64_BLOCK == 0
    }

    private fun looksLikePath(value: String): Boolean = value.contains(PATH_SEPARATOR_UNIX) ||
        value.contains(PATH_SEPARATOR_WINDOWS)

    private fun referenceHash(reference: Any): String? = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val input = when (reference) {
            is ByteArray -> reference
            else -> reference.toString().toByteArray()
        }
        digest.digest(input).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * 用「正确字体的 glyph 顺序」还原被错误字体打乱的字形。
     *
     * @param filter true 时删除在错误字体里没有轮廓数据的字符（通常是干扰字符）
     */
    fun replace(
        text: String,
        errorFont: QueryTrueTypeFont?,
        correctFont: QueryTrueTypeFont?,
        filter: Boolean,
    ): String {
        if (errorFont == null || correctFont == null) return text

        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            i += Character.charCount(codePoint)
            out.append(restoreOne(codePoint, errorFont, correctFont, filter))
        }
        return out.toString()
    }

    /** 还原单个码点；返回空串表示该字符应被丢弃。 */
    private fun restoreOne(
        codePoint: Int,
        errorFont: QueryTrueTypeFont,
        correctFont: QueryTrueTypeFont,
        filter: Boolean,
    ): String {
        // 正常空白原样保留
        if (errorFont.isBlankUnicode(codePoint)) return String(Character.toChars(codePoint))

        var glyph = errorFont.getGlyfByUnicode(codePoint)
        // 轮廓索引 0 是保留位，等同于「无字形」
        if (errorFont.getGlyfIdByUnicode(codePoint) == 0) glyph = null

        if (filter && glyph == null) return ""

        val restored = correctFont.getUnicode(glyph)
        return String(Character.toChars(if (restored != 0) restored else codePoint))
    }

    private companion object {
        const val CACHE_LIMIT = 8

        /** 短于此长度不认为是 base64 字体数据。 */
        const val MIN_BASE64_LENGTH = 64

        /** base64 每个编码块的长度。 */
        const val BASE64_BLOCK = 4

        const val PATH_SEPARATOR_UNIX = '/'
        const val PATH_SEPARATOR_WINDOWS = '\\'
    }
}
