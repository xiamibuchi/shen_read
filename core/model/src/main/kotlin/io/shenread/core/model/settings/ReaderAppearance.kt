// Numeric bounds and preset colours are the user-visible appearance specification.
@file:Suppress("MagicNumber")

package io.shenread.core.model.settings

enum class ReaderTextAlignment { START, JUSTIFY, CENTER, END }

enum class ReaderColumnMode { AUTO, SINGLE, DOUBLE }
enum class ReaderTexture { NONE, PAPER, XUAN, PARCHMENT }

val ReaderTexture.assetPath: String? get() = when (this) {
    ReaderTexture.NONE -> null
    ReaderTexture.PAPER, ReaderTexture.XUAN -> "reader-textures/xuan.webp"
    ReaderTexture.PARCHMENT -> "reader-textures/parchment.webp"
}
enum class ReaderImageMode { TILE, FIT, FILL }

data class ReaderFontAsset(val id: String, val name: String, val bytes: Long)
data class ReaderImageAsset(val id: String, val name: String, val bytes: Long, val width: Int, val height: Int)

data class ReaderBackground(
    val id: String,
    val name: String,
    val backgroundArgb: Int,
    val textArgb: Int,
    val texture: ReaderTexture = ReaderTexture.NONE,
    val imageId: String? = null,
    val imageMode: ReaderImageMode = ReaderImageMode.FILL,
    val opacity: Float = .15f,
    val cropX: Float = .5f,
    val cropY: Float = .5f,
    val zoom: Float = 1f,
    val followAppTheme: Boolean = false,
) {
    fun normalized() = copy(
        id = id.take(80), name = name.trim().take(40).ifBlank { "自定义背景" },
        backgroundArgb = backgroundArgb or ALPHA, textArgb = textArgb or ALPHA,
        imageId = imageId?.takeIf(::isReaderAssetId),
        opacity = opacity.bounded(0f, 1f, .15f),
        cropX = cropX.bounded(0f, 1f, .5f), cropY = cropY.bounded(0f, 1f, .5f),
        zoom = zoom.bounded(1f, 4f, 1f),
    )
    private companion object {
        const val ALPHA = -0x1000000
    }
}

object ReaderBackgroundPresets {
    val appTheme = ReaderBackground("app-theme", "跟随应用主题", -1, 0xff333333.toInt(), followAppTheme = true)
    val white = ReaderBackground("white", "白色", -1, 0xff333333.toInt())
    val yellow = ReaderBackground("yellow", "米黄", 0xffeadcc4.toInt(), 0xff3a3226.toInt())
    val green = ReaderBackground("green", "浅绿", 0xffdce8d2.toInt(), 0xff303b2e.toInt())
    val gray = ReaderBackground("gray", "雾灰", 0xffe4e5e7.toInt(), 0xff333333.toInt())
    val night = ReaderBackground("night", "夜间", 0xff1a1a1a.toInt(), 0xffb0b0b0.toInt())
    val xuan = white.copy(
        id = "xuan",
        name = "宣纸",
        backgroundArgb = 0xfff7f6f1.toInt(),
        texture = ReaderTexture.XUAN,
        opacity = .2f,
    )
    val parchment = yellow.copy(
        id = "parchment",
        name = "羊皮纸",
        backgroundArgb = 0xffead8b7.toInt(),
        texture = ReaderTexture.PARCHMENT,
        opacity = .2f,
    )
    val solid = listOf(white, yellow, green, gray, night)
    val textured = listOf(xuan, parchment)
    val all = solid + textured
}

fun ReaderSettings.resolvedBackground(): ReaderBackground = if (nightMode) {
    ReaderBackgroundPresets.night
} else {
    background?.normalized()?.withUpdatedPresetOpacity() ?: when (theme) {
        ReaderTheme.PAPER -> ReaderBackgroundPresets.white.copy(
            id = "legacy-paper",
            backgroundArgb = 0xfff6f1e7.toInt(),
        )

        ReaderTheme.SEPIA -> ReaderBackgroundPresets.yellow

        ReaderTheme.DARK -> ReaderBackgroundPresets.night
    }
}

private fun ReaderBackground.withUpdatedPresetOpacity(): ReaderBackground {
    if (imageId != null || opacity != 1f) return this
    val preset = ReaderBackgroundPresets.textured.firstOrNull { it.id == id && it.texture == texture } ?: return this
    return copy(opacity = preset.opacity)
}

fun ReaderSettings.isNightReading(): Boolean = resolvedBackground().let {
    it.id == ReaderBackgroundPresets.night.id || (it.followAppTheme && it.id == "app-theme-dark")
}

fun ReaderSettings.toggleDayNight(): ReaderSettings = when {
    nightMode -> copy(nightMode = false)
    isNightReading() -> copy(theme = ReaderTheme.PAPER, background = ReaderBackgroundPresets.white)
    else -> copy(nightMode = true)
}

fun isReaderAssetId(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

fun ReaderSettings.normalized(): ReaderSettings = copy(
    brightness = brightness.bounded(.01f, 1f, .5f),
    textSizeSp = textSizeSp.bounded(10f, 40f, 18f),
    lineSpacingMultiplier = lineSpacingMultiplier.bounded(1f, 2.4f, 1.6f),
    paragraphSpacingEm = paragraphSpacingEm.bounded(0f, 3f, 1.0f),
    paragraphBeforeDp = 0f,
    letterSpacingEm = letterSpacingEm.bounded(0f, .5f, 0f),
    paragraphIndent = if (paragraphIndent.isEmpty()) "" else ReaderSettings.DEFAULT_INDENT,
    fontId = fontId.takeIf { it in listOf("system", "serif", "sans", "mono") || isReaderAssetId(it) } ?: "system",
    fontWeight = fontWeight.coerceIn(100, 900),
    horizontalMarginPercent = horizontalMarginPercent.bounded(0f, 20f, 4f),
    verticalMarginEm = verticalMarginEm.bounded(0f, 3f, 1f),
    background = background?.normalized(),
    autoTurnIntervalSeconds = ReaderSettings.autoTurnIntervalOption(autoTurnIntervalSeconds),
    pageTurnDurationMs = pageTurnDurationMs.coerceIn(
        ReaderSettings.MIN_PAGE_TURN_DURATION_MS,
        ReaderSettings.MAX_PAGE_TURN_DURATION_MS,
    ),
    comicLayout = if (comicLayout == ComicLayoutMode.WEBTOON) ComicLayoutMode.CONTINUOUS_PAGES else comicLayout,
    comicPageSpacingDp = (if (comicLayout == ComicLayoutMode.WEBTOON) 0 else comicPageSpacingDp).coerceIn(
        ReaderSettings.MIN_COMIC_PAGE_SPACING_DP,
        ReaderSettings.MAX_COMIC_PAGE_SPACING_DP,
    ),
    comicPreloadPages = comicPreloadPages.coerceIn(
        ReaderSettings.MIN_COMIC_PRELOAD_PAGES,
        ReaderSettings.MAX_COMIC_PRELOAD_PAGES,
    ),
)

private fun Float.bounded(minimum: Float, maximum: Float, fallback: Float) =
    if (isFinite()) coerceIn(minimum, maximum) else fallback
