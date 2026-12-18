package io.shenread.core.model.settings

/**
 * 正文替换规则。
 *
 * 字段与 Legado / Sigma 的 `ReplaceRule` 对齐：
 * 除了「匹配/替换」，关键在于**作用域** —— 同一条广告词在正文要删、
 * 在标题里可能要保留，所以三个作用域开关是分开的。
 */
data class ReplaceRule(
    val id: Long = 0,
    /** 规则名/摘要，列表里显示，也是用户识别规则的唯一线索。 */
    val name: String,
    val pattern: String,
    val replacement: String = "",
    val isRegex: Boolean = false,
    val enabled: Boolean = true,
    /** 分组名，用于列表分组筛选。 */
    val group: String? = null,
    /** 应用顺序（小的先执行）。顺序会影响结果，例如「先去水印再去空行」。 */
    val sortOrder: Int = 0,
    /** 作用于章节标题。 */
    val scopeTitle: Boolean = false,
    /** 作用于书名/作者（书源信息）。 */
    val scopeSource: Boolean = false,
    /** 作用于正文。 */
    val scopeContent: Boolean = true,
    /** null = 全局生效；否则只对该书源生效。 */
    val scopeSourceUrl: String? = null,
    /** Legado book-name/source-URL scope; exclusions take precedence. */
    val scope: String? = null,
    val excludeScope: String? = null,
    val timeoutMillisecond: Long = 3000,
) {
    /** 至少要有一个作用域，否则规则永远不生效（保存时应拦住）。 */
    val hasAnyScope: Boolean get() = scopeTitle || scopeSource || scopeContent
    val effectiveTimeoutMs: Long get() = timeoutMillisecond.takeIf { it > 0 } ?: 3000

    fun appliesTo(sourceUrl: String?, bookName: String? = null): Boolean {
        if (scopeSourceUrl != null && scopeSourceUrl != sourceUrl) return false
        val identities = listOfNotNull(sourceUrl, bookName).filter(String::isNotBlank)
        fun String.includesIdentity(): Boolean = identities.any { contains(it, ignoreCase = true) }
        if (!excludeScope.isNullOrBlank() && excludeScope.includesIdentity()) return false
        return scope.isNullOrBlank() || scope.includesIdentity()
    }
}
