package io.shenread.feature.reader.navigation

import kotlinx.serialization.Serializable

/**
 * 阅读器路由。
 *
 * `chapterIndex` 是章节目录里的序号（与旧项目 `BookChapter.index` 语义一致），
 * 不是「从 1 开始的第几章」——书源规则依赖这个含义。
 */
@Serializable
data class ReaderRoute(val bookId: String, val chapterIndex: Int = -1, val openToc: Boolean = false)
