package io.shenread.core.model.book

/**
 * 书架里的书。
 *
 * 只保留样板 feature 需要的字段；迁移期按 feature 逐步补齐，
 * 但 `name` / `author` / `bookUrl` / `origin` 语义必须与旧 schema 完全一致。
 */
data class Book(
    val id: BookId,
    val name: String,
    val author: String,
    /** 书源 URL；本地书为 "loc_book" 前缀，与旧项目约定一致。 */
    val origin: String,
    val coverUrl: String?,
    val intro: String?,
    val groupId: Long,
    val totalChapterCount: Int,
    val lastReadChapterTitle: String?,
    val lastReadAt: Long?,
    val updatedAt: Long,
    /** 当前书源的详情地址；换源时保留 id，只更新此地址。 */
    val sourceBookUrl: String = id.value,
    val type: BookType = BookType.TEXT,
    val customCoverUrl: String? = null,
) {
    val effectiveCoverUrl: String? get() = customCoverUrl ?: coverUrl
    val isLocal: Boolean get() = origin.startsWith("loc_book")

    /** Script-facing URL follows the current source while id stays stable after a source change. */
    val bookUrl: String get() = sourceBookUrl
}
