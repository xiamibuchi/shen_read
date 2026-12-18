package io.shenread.feature.reader.page

import android.graphics.Typeface
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.shenread.core.model.settings.ReaderColumnMode
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderTextAlignment

/** 默认正文颜色：低对比度深灰，避免长时间阅读的视觉疲劳。 */
private val DEFAULT_TEXT_COLOR_ARGB: Int = Color(0xFF333333).toArgb()

/** 默认背景：米白纸张色。 */
private val DEFAULT_BACKGROUND_ARGB: Int = Color(0xFFF6F1E7).toArgb()

/**
 * 阅读排版参数。
 *
 * 用 [Immutable] 标注是因为它会被 Compose 作为参数传递：
 * 不加的话编译器无法判断稳定性，AndroidView 的 update 会在每次重组时触发，
 * 导致重复分页。
 */
@Immutable
data class ReaderStyle(
    val textSizeSp: Float = 18f,
    val lineSpacingMultiplier: Float = 1.6f,
    val lineSpacingExtra: Float = 0f,
    /** 字间距（em）。0 表示使用字体默认值。 */
    val letterSpacingEm: Float = 0f,
    /** Visual first-line indentation; original character offsets remain unchanged. */
    val paragraphIndent: String = "　　",
    val paragraphBeforePx: Float = 0f,
    val paragraphAfterPx: Float = 0f,
    val alignment: ReaderTextAlignment = ReaderTextAlignment.JUSTIFY,
    val typeface: Typeface? = null,
    val horizontalMarginDp: Float = 16f,
    val verticalMarginDp: Float = 12f,
    val textColorArgb: Int = DEFAULT_TEXT_COLOR_ARGB,
    /** 阅读区背景色。纸张色不跟随 Material 主题，由阅读设置单独控制。 */
    val backgroundColorArgb: Int = DEFAULT_BACKGROUND_ARGB,
    /** 右侧点击翻页区起始比例。 */
    val nextZoneFraction: Float = 0.7f,
    /** 左侧点击翻页区结束比例。 */
    val previousZoneFraction: Float = 0.3f,
    val swipeThresholdPx: Float = 60f,
    val tapSlopPx: Float = 24f,
    val pageTurnEffect: ReaderPageTurnEffect = ReaderPageTurnEffect.SLIDE,
    val pageTurnDurationMs: Int = 200,
    val columnMode: ReaderColumnMode = ReaderColumnMode.AUTO,
    val columns: Int = 1,
) {
    internal val continuousLayoutKey: List<Any?> get() = listOf(
        textSizeSp, lineSpacingMultiplier, lineSpacingExtra, letterSpacingEm, paragraphIndent,
        paragraphBeforePx, paragraphAfterPx, alignment, typeface,
    )
    internal val layoutKey: List<Any?> get() = continuousLayoutKey + columns
    internal val pageContentKey: List<Any?> get() = layoutKey + listOf(
        horizontalMarginDp,
        verticalMarginDp,
        textColorArgb,
        backgroundColorArgb,
        columnMode,
        pageTurnEffect == ReaderPageTurnEffect.SCROLL,
    )

    val textColor: Int get() = textColorArgb

    val backgroundColor: Int get() = backgroundColorArgb

    fun textSizePx(metrics: DisplayMetrics): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp, metrics)
}
