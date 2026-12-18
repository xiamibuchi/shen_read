package io.shenread.feature.bookinfo.navigation

import kotlinx.serialization.Serializable

/**
 * 书籍详情路由。
 *
 * 参数用 [io.shenread.core.model.book.BookId] 的字符串值传递 —— value class 在序列化层
 * 退化为 String，进入 ViewModel 时再包回去，保证类型安全不泄漏到路由定义。
 */
@Serializable
data class BookInfoRoute(val bookId: String, val sourceOnly: Boolean = false)

/** Floating destination keeps the reader's Android view mounted while showing full-screen details. */
@Serializable
data class ReaderBookInfoRoute(val bookId: String, val sourceOnly: Boolean = false)
