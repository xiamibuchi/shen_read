package io.shenread.core.model.book

enum class BookType(val sourceValue: Int, val label: String) {
    TEXT(0, "文本"),
    AUDIO(1, "音频"),
    IMAGE(2, "漫画"),
    FILE(3, "文件"),
    VIDEO(4, "视频"),
    ;

    companion object {
        fun fromSource(value: Int): BookType = entries.firstOrNull { it.sourceValue == value } ?: TEXT
    }
}
