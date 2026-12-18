package io.shenread.core.epub

/** Resource writing flow, independent of the publication's spine order or the device's UI direction. */
internal enum class EpubWritingAxis(val vertical: Boolean, val forwardSign: Int) {
    HORIZONTAL(false, 1),
    VERTICAL_RL(true, -1),
    VERTICAL_LR(true, 1),
    ;

    fun scrollSign(forward: Boolean): Int = forwardSign * if (forward) 1 else -1
    fun gestureForward(dx: Float): Boolean = if (this == VERTICAL_RL) dx > 0 else dx < 0

    companion object {
        fun fromCss(value: String): EpubWritingAxis = when (value.trim().lowercase()) {
            "vertical-rl", "sideways-rl" -> VERTICAL_RL
            "vertical-lr", "sideways-lr" -> VERTICAL_LR
            else -> HORIZONTAL
        }
    }
}

/** CSS scroll offsets are authoritative for vertical documents, including subpixel chapter edges. */
internal object EpubVerticalScroll {
    val edge = """
        (function(){var r=document.scrollingElement,max=Math.max(0,r.scrollWidth-innerWidth),p=Math.abs(r.scrollLeft);
          return max<=1?2:p>=max-1?1:p<=1?-1:0;})();
    """.trimIndent()

    fun step(sign: Int) = """
        (function(){var r=document.scrollingElement,max=Math.max(0,r.scrollWidth-innerWidth),before=r.scrollLeft;
          var p=Math.abs(before),forward=$sign===(getComputedStyle(document.body).writingMode.endsWith('-lr')?1:-1);
          if(forward?max-p<=1:p<=1)return false;
          r.scrollLeft=Math.max(-max,Math.min(max,before+$sign*innerWidth*.85));
          return Math.abs(r.scrollLeft-before)>1/devicePixelRatio;})();
    """.trimIndent()
}
