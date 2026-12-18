package io.shenread.core.model.settings

/** 阅读主题。纸张色不跟随 Material 配色，是可选项。 */
enum class ReaderTheme { PAPER, SEPIA, DARK }

/** Reading-only keep-awake lease; SYSTEM leaves Android's policy unchanged. */
enum class ReaderScreenTimeout(val durationMillis: Long) {
    SYSTEM(0),
    ONE_MINUTE(60_000),
    TWO_MINUTES(120_000),
    FIVE_MINUTES(300_000),
    TEN_MINUTES(600_000),
    THIRTY_MINUTES(1_800_000),
    ALWAYS(-1),
}

/**
 * 阅读排版设置。
 *
 * 参数选取参考旧版阅读器 的 `ReadBookConfig`（约 30 个可调项）里
 * 真正影响「读着舒不舒服」的那部分：字号、行距、段距、字距、缩进、
 * 正文净化里的实体解码开关。
 *
 * 字体与背景图片仅保存自有资源 ID，文件交给独立资产仓库管理；
 * 翻页效果单独演进。background=null 用于兼容旧三主题颜色。
 */
data class ReaderSettings(
    val textSizeSp: Float = 18f,
    /** Internal default tracking; manually chosen sizes remain unchanged on every screen. */
    val useDefaultTextSize: Boolean = true,
    val lineSpacingMultiplier: Float = 1.6f,
    val theme: ReaderTheme = ReaderTheme.PAPER,
    /** 段间距（em），0 表示段与段紧挨。 */
    val paragraphSpacingEm: Float = 1.0f,
    /** 字间距（em），0 表示默认。 */
    val letterSpacingEm: Float = 0f,
    /** 空串关闭；开启时固定为两个全角空格。 */
    val paragraphIndent: String = DEFAULT_INDENT,
    /**
     * 是否对正文做通用 HTML 实体解码（`&hellip;` → `…`）。
     *
     * 默认开启。关掉的场景：书源作者已经把实体处理干净，
     * 或正文里确实要保留字面量 `&amp;`。
     */
    val decodeHtmlEntities: Boolean = true,
    val fontId: String = "system",
    val fontWeight: Int = 400,
    val alignment: ReaderTextAlignment = ReaderTextAlignment.JUSTIFY,
    /** Each side as a percentage of the reading window width, independent of font size. */
    val horizontalMarginPercent: Float = 4f,
    val verticalMarginEm: Float = 1f,
    val paragraphBeforeDp: Float = 0f,
    val columnMode: ReaderColumnMode = ReaderColumnMode.AUTO,
    val background: ReaderBackground? = null,
    /** Night is an overlay: keep the selected daytime background for the return trip. */
    val nightMode: Boolean = false,
    val eyeComfort: Boolean = false,
    val screenTimeout: ReaderScreenTimeout = ReaderScreenTimeout.SYSTEM,
    val followSystemBrightness: Boolean = true,
    /** Last manual reading-window brightness; never writes Android's global setting. */
    val brightness: Float = .5f,
    val showChapterName: Boolean = true,
    val showTimeBattery: Boolean = true,
    val pageTurnEffect: ReaderPageTurnEffect = ReaderPageTurnEffect.SLIDE,
    val pageTurnDurationMs: Int = DEFAULT_PAGE_TURN_DURATION_MS,
    /** Seconds between automatic page turns; only used while the reader runs auto turn. */
    val autoTurnIntervalSeconds: Int = DEFAULT_AUTO_TURN_INTERVAL_SECONDS,
    /** Volume down turns to the next screen, volume up returns to the previous one. */
    val volumeKeyPageTurn: Boolean = true,
    val comicDirection: ComicReadingDirection = ComicReadingDirection.LEFT_TO_RIGHT,
    val comicLayout: ComicLayoutMode = ComicLayoutMode.HORIZONTAL_PAGED,
    val comicPageSpacingDp: Int = 0,
    val comicPreloadPages: Int = 2,
    val comicPageMode: ComicPageMode = ComicPageMode.SINGLE,
    val comicCoverAlone: Boolean = true,
    val comicSpreadMode: ComicSpreadMode = ComicSpreadMode.KEEP,
    val comicCropBorders: Boolean = false,
    val comicEnhance: Boolean = false,
    val comicBackgroundMode: ComicBackgroundMode = ComicBackgroundMode.READER,
) {
    companion object {
        const val MIN_PAGE_TURN_DURATION_MS = 100
        const val MAX_PAGE_TURN_DURATION_MS = 200
        const val DEFAULT_PAGE_TURN_DURATION_MS = 200

        const val DEFAULT_AUTO_TURN_INTERVAL_SECONDS = 30

        /** Choices exposed by both reading appearance and global reading settings. */
        val AUTO_TURN_INTERVAL_OPTIONS =
            listOf(2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 20, 25, 30, 40, 50, 60, 90, 120)

        const val MIN_COMIC_PAGE_SPACING_DP = 0
        const val MAX_COMIC_PAGE_SPACING_DP = 96
        const val MIN_COMIC_PRELOAD_PAGES = 0
        const val MAX_COMIC_PRELOAD_PAGES = 8
        const val MIN_TEXT_SIZE = 10f
        const val MAX_TEXT_SIZE = 40f
        const val TEXT_SIZE_STEP = 1f

        const val MIN_LINE_SPACING = 1.0f
        const val MAX_LINE_SPACING = 2.4f
        const val LINE_SPACING_STEP = 0.1f

        const val MIN_PARAGRAPH_SPACING = 0f
        const val MAX_PARAGRAPH_SPACING = 3f

        const val MIN_LETTER_SPACING = 0f
        const val MAX_LETTER_SPACING = 0.5f

        /** 两个全角空格，中文排版惯例。 */
        const val DEFAULT_INDENT = "\u3000\u3000"

        /** 缩进开关：关闭 / 两字。 */
        val INDENT_OPTIONS = listOf("", DEFAULT_INDENT)

        /** Snap any stored interval to a supported option so the UI always shows a selection. */
        fun autoTurnIntervalOption(seconds: Int): Int =
            AUTO_TURN_INTERVAL_OPTIONS.minByOrNull { kotlin.math.abs(it - seconds) }
                ?: DEFAULT_AUTO_TURN_INTERVAL_SECONDS
    }

    fun withGoodTextSize(delta: Float): ReaderSettings =
        copy(textSizeSp = (textSizeSp + delta).coerceIn(MIN_TEXT_SIZE, MAX_TEXT_SIZE))

    fun withGoodLineSpacing(delta: Float): ReaderSettings =
        copy(lineSpacingMultiplier = (lineSpacingMultiplier + delta).coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING))
}
