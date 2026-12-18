package io.shenread.core.model.book

/** 书架排序方式。 */
enum class BookshelfSort(val label: String) {
    /** 按最后阅读或首次加入时间倒序，置顶始终优先。 */
    RECENT_READ("最后阅读时间"),

    /** 最近更新优先。 */
    RECENT_UPDATE("内容更新"),

    /** 按书名。 */
    NAME("书名"),
    AUTHOR("作者"),

    /** 用户拖动调整的顺序。 */
    MANUAL("手动排序"),
}
