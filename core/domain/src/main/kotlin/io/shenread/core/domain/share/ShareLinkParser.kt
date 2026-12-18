package io.shenread.core.domain.share

import com.google.gson.JsonParser

/**
 * 书源分享文本解析（「关联导入」用）。
 *
 * 用户拿到的分享内容形态很杂，同一个剪贴板里可能是：
 * - `yuedu://booksource/importonline?src=https://.../bookSource.json`（App 一键导入链接）
 * - `https://.../bookSource.json`（直链）
 * - 整段书源 JSON
 * - 带说明文字的混合文本（"我的书源：https://xxx.json 快导入"）
 *
 * 所以不能假设输入干净，必须从任意文本里把「能用的东西」挖出来。
 */
object ShareLinkParser {

    /** 解析结果。 */
    sealed interface Result {
        /** 直接是书源 JSON，可以立即导入。 */
        data class InlineJson(val json: String) : Result

        /** 远程地址，需要先下载再导入。 */
        data class RemoteUrl(val url: String) : Result

        /** 什么都没识别出来。 */
        data object Unrecognized : Result
    }

    /** App 自己的一键导入 scheme。 */
    private val CUSTOM_SCHEMES = listOf("yuedu://", "ireader://")

    private val REMOVED_SCHEME_PATTERN = Regex("""legado://[^\s"'<>，。）】]+""", RegexOption.IGNORE_CASE)

    private val URL_PATTERN = Regex("""https?://[^\s"'<>）)】]+""")

    /** 链接后面常被粘上中文标点，必须剥掉，否则下载时 404。 */
    private val TRAILING_PUNCTUATION = charArrayOf(
        '.', ',', ';', ':', '!', '?',
        '。', '，', '；', '：', '！', '？', '、', '）', '】', '》', '」', '』',
    )

    fun parse(raw: String?): Result {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return Result.Unrecognized

        // 1) 整段就是 JSON（以 { 或 [ 开头且能解析）
        if (text.startsWith("{") || text.startsWith("[")) {
            val parsed = runCatching { JsonParser.parseString(text) }.isSuccess
            if (parsed) return Result.InlineJson(text)
        }

        // 2) 自定义 scheme：把里面的 src 参数取出来
        val supportedText = text.replace(REMOVED_SCHEME_PATTERN, " ")
        extractCustomSchemeUrl(supportedText)?.let { return Result.RemoteUrl(it) }

        // 3) 文本里出现的 http(s) 链接，优先挑 json 结尾的
        val urls = URL_PATTERN.findAll(supportedText).map { it.value.trimEnd(*TRAILING_PUNCTUATION) }.toList()
        val preferred = urls.firstOrNull { it.substringBefore('?').endsWith(".json", ignoreCase = true) }
            ?: urls.firstOrNull()
        if (preferred != null) return Result.RemoteUrl(preferred)

        return Result.Unrecognized
    }

    /**
     * 从 `yuedu://booksource/importonline?src=<url>` 里取出 `<url>`。
     *
     * 不直接用 `Uri.parse`：这里在纯 JVM 层（可单测），且需要容忍
     * 链接被人加了中文说明、换行、尾部标点的情况。
     */
    private fun extractCustomSchemeUrl(text: String): String? {
        val scheme = CUSTOM_SCHEMES.firstOrNull { text.contains(it, ignoreCase = true) } ?: return null
        val start = text.indexOf(scheme, ignoreCase = true)
        val tail = text.substring(start)
        // 链接到空白或中文标点为止
        val end = tail.indexOfFirst { it.isWhitespace() || it in "，。）】\"" }
        val link = if (end >= 0) tail.substring(0, end) else tail

        val query = link.substringAfter('?', "").takeIf { it.isNotEmpty() } ?: return null
        return query.split('&')
            .map { it.split('=', limit = 2) }
            .firstOrNull { it.size == 2 && it[0].equals("src", ignoreCase = true) }
            ?.get(1)
            ?.takeIf { it.startsWith("http", ignoreCase = true) }
    }
}
