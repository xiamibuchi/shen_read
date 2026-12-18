package io.shenread.core.model.settings

/** Percentage spacing uses the portrait width (the shorter window side), so rotating keeps it. */
fun readerPortraitWidth(width: Float, height: Float): Float = minOf(width, height)

/** Each side in dp, as a share of the portrait width; rotation does not change the side margins. */
fun ReaderSettings.horizontalMarginDp(windowWidthPx: Int, windowHeightPx: Int, density: Float): Float =
    readerPortraitWidth(windowWidthPx.toFloat(), windowHeightPx.toFloat()) *
        horizontalMarginPercent / PERCENT_SCALE / density

/** One policy for text columns and fixed-page spreads, based on the available window. */
fun ReaderSettings.readingColumns(
    widthDp: Float,
    heightDp: Float,
    vertical: Boolean = false,
    fixed: Boolean = false,
    fontScale: Float = 1f,
): Int = readerColumns(
    columnMode,
    widthDp,
    heightDp,
    if (fixed) 0f else textSizeSp * fontScale,
    readerPortraitWidth(widthDp, heightDp) * horizontalMarginPercent / PERCENT_SCALE,
    vertical || pageTurnEffect == ReaderPageTurnEffect.SCROLL,
)

private const val PERCENT_SCALE = 100f

@Suppress("MagicNumber")
fun readerColumns(
    mode: ReaderColumnMode,
    widthDp: Float,
    heightDp: Float,
    textSizeDp: Float,
    marginDp: Float,
    continuous: Boolean = false,
): Int {
    if (continuous || mode == ReaderColumnMode.SINGLE) return 1
    val minimum = maxOf(300f, textSizeDp * 14f)
    if ((widthDp - marginDp * 2 - 32f) / 2 < minimum || heightDp < 320f) return 1
    return if (mode == ReaderColumnMode.DOUBLE ||
        (widthDp >= 840f && heightDp >= 480f && widthDp > heightDp)
    ) {
        2
    } else {
        1
    }
}
