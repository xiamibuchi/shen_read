package io.shenread.core.model.book

/**
 * 章节元数据。
 *
 * `index` 是章节目录里的序号，与旧项目 `BookChapter.index` 语义保持一致 ——
 * 书源规则里的 `chapter.index` 取值依赖它，不能改成从 1 开始的自然数。
 */
data class BookChapter(
    val bookId: BookId,
    val index: Int,
    val title: String,
    /** 音量/卷标题章节，无正文，阅读时跳过的。 */
    val isVolume: Boolean = false,
    /** 书源给出的章节 URL，未解析时可为空（本地书）。 */
    val url: String? = null,
    val isVip: Boolean = false,
    val isPay: Boolean = false,
    val updateTime: String? = null,
)
