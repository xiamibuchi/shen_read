package io.shenread.core.model.book

/** Opaque saved-mark colors; selection/search/speech keep their separate translucent fills. */
object AnnotationStyle {
    val colors = listOf(0xFFCC8B22.toInt(), 0xFF559967.toInt(), 0xFFC96464.toInt(), 0xFF528EC5.toInt())
    const val LINE_WIDTH_DP = 3
    fun color(index: Int) = colors[Math.floorMod(index, colors.size)]
}
