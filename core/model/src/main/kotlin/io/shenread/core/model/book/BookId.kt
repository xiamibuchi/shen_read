package io.shenread.core.model.book

import kotlin.jvm.JvmInline

/**
 * 书籍的稳定标识。
 *
 * 用 value class 包一层，避免把 `String` 传来传去导致「书源 URL」和「书名」
 * 这类完全不同语义的字符串在同一签名位置被误用。
 *
 * 初始值兼容旧项目 bookUrl，换源后仍保持不变；当前源地址由 Book.sourceBookUrl 保存。
 */
@JvmInline
value class BookId(val value: String) {
    init {
        require(value.isNotBlank()) { "BookId 不能为空" }
    }

    override fun toString(): String = value
}
