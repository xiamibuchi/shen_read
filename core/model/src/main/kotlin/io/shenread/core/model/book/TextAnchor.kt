package io.shenread.core.model.book

import kotlin.jvm.JvmInline

/**
 * 正文位置的稳定锚点：**章节内的字符偏移**。
 *
 * 为什么不用页码：字号、行距、屏幕旋转都会让页码变化，
 * 同一条书签在 18sp 时指向第 3 页、在 24sp 时可能指向第 5 页 —— 用户的标记会漂。
 * 字符偏移与排版无关，是唯一稳定的位置表示。
 *
 * 高亮区间也用同一套坐标：`[start, end)` 是左闭右开区间，
 * 与 Kotlin `IntRange`/`until` 语义一致，避免首尾字符重复或漏掉。
 */
@JvmInline
value class CharOffset(val value: Int) {
    init {
        require(value >= 0) { "字符偏移不能为负" }
    }

    override fun toString(): String = value.toString()
}

/** 章节内的一段文字（高亮/划线的作用域）。 */
data class TextRange(val start: CharOffset, val end: CharOffset) {
    init {
        require(end.value >= start.value) { "区间结束不能早于开始" }
    }

    val length: Int get() = end.value - start.value
    val isEmpty: Boolean get() = length == 0

    /** 供 `String.substring` / `StaticLayout` 直接使用的半开区间。 */
    fun asIntRange(): IntRange = start.value until end.value

    operator fun contains(offset: Int): Boolean = offset in start.value until end.value

    /** 与另一个区间的交集；无交集返回 null。 */
    fun intersect(other: TextRange): TextRange? {
        val from = maxOf(start.value, other.start.value)
        val to = minOf(end.value, other.end.value)
        return if (from >= to) null else TextRange(CharOffset(from), CharOffset(to))
    }

    companion object {
        fun of(start: Int, end: Int): TextRange =
            TextRange(CharOffset(minOf(start, end)), CharOffset(maxOf(start, end)))
    }
}
