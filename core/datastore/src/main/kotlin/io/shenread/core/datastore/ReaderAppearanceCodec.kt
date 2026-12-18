// Stable version-one schema defaults, not inferred SDK values.
@file:Suppress("MagicNumber")

package io.shenread.core.datastore

import io.shenread.core.model.settings.*
import org.json.JSONObject

/** Explicit field names keep persisted preferences independent of reflection/R8. */
object ReaderAppearanceCodec {
    private val bookFields = setOf(
        "size", "defaultSize", "line", "afterEm", "letters", "indent", "font", "weight", "alignment",
        "horizontalPercent", "verticalEm", "before", "columns", "pageTurn", "pageTurnDurationMs",
        "comicDirection", "comicAxis", "comicTurnMode", "comicPageSpacingDp", "comicPageMode", "comicCoverAlone",
        "comicCropBorders", "comicEnhance", "comicBackgroundMode",
    )
    private val presetLayoutFields = setOf("comicAxis", "comicTurnMode")

    internal fun withBookOverrides(global: ReaderSettings, overrides: JSONObject?): ReaderSettings =
        if (overrides == null) {
            global
        } else {
            decode(
                encode(global).apply {
                    bookFields.forEach { key -> if (overrides.has(key)) put(key, overrides.get(key)) }
                },
            )
        }

    internal fun editBookOverrides(
        overrides: JSONObject,
        base: ReaderSettings,
        updated: ReaderSettings,
        preset: Boolean,
    ) {
        val before = encode(base)
        val after = encode(updated)
        val sizeChanged = before.get("size") != after.get("size") ||
            before.get("defaultSize") != after.get("defaultSize")
        val presetExtra = if (updated.comicLayout.axis == ComicReadingAxis.VERTICAL) {
            "comicPageSpacingDp"
        } else {
            "comicDirection"
        }
        bookFields.forEach { key ->
            val pinSize = sizeChanged && (key == "size" || key == "defaultSize")
            val pinPreset = preset && (key in presetLayoutFields || key == presetExtra)
            if (pinSize || pinPreset || before.get(key) != after.get(key)) overrides.put(key, after.get(key))
        }
    }

    fun encode(value: ReaderSettings): JSONObject = value.normalized().let { settings ->
        JSONObject().apply {
            put("size", settings.textSizeSp)
            put("defaultSize", settings.useDefaultTextSize)
            put("line", settings.lineSpacingMultiplier)
            put("theme", settings.theme.name)
            put("nightMode", settings.nightMode)
            put("eyeComfort", settings.eyeComfort)
            put("screenTimeout", settings.screenTimeout.name)
            put("followSystemBrightness", settings.followSystemBrightness)
            put("brightness", settings.brightness)
            put("showChapterName", settings.showChapterName)
            put("showTimeBattery", settings.showTimeBattery)
            put("afterEm", settings.paragraphSpacingEm)
            put("letters", settings.letterSpacingEm)
            put("indent", settings.paragraphIndent)
            put("decode", settings.decodeHtmlEntities)
            put("font", settings.fontId)
            put("weight", settings.fontWeight)
            put("alignment", settings.alignment.name)
            put("horizontalPercent", settings.horizontalMarginPercent)
            put("verticalEm", settings.verticalMarginEm)
            put("before", settings.paragraphBeforeDp)
            put("columns", settings.columnMode.name)
            put("pageTurn", settings.pageTurnEffect.name)
            put("pageTurnDurationMs", settings.pageTurnDurationMs)
            put("autoTurnInterval", settings.autoTurnIntervalSeconds)
            put("volumeKeyPageTurn", settings.volumeKeyPageTurn)
            put("comicDirection", settings.comicDirection.name)
            put("comicLayout", settings.comicLayout.name)
            put("comicAxis", settings.comicLayout.axis.name)
            put("comicTurnMode", settings.comicLayout.turnMode.name)
            put("comicPageSpacingDp", settings.comicPageSpacingDp)
            put("comicPreloadPages", settings.comicPreloadPages)
            put("comicPageMode", settings.comicPageMode.name)
            put("comicCoverAlone", settings.comicCoverAlone)
            put("comicSpreadMode", settings.comicSpreadMode.name)
            put("comicCropBorders", settings.comicCropBorders)
            put("comicEnhance", settings.comicEnhance)
            put("comicBackgroundMode", settings.comicBackgroundMode.name)
            settings.background?.let { put("background", encodeBackground(it)) }
        }
    }

    fun decode(json: JSONObject): ReaderSettings = ReaderSettings(
        textSizeSp = json.optDouble("size", 18.0).toFloat(),
        useDefaultTextSize = json.optBoolean("defaultSize", true),
        lineSpacingMultiplier = json.optDouble("line", 1.6).toFloat(),
        theme = enumValue(json.optString("theme"), ReaderTheme.PAPER),
        nightMode = json.optBoolean("nightMode", false),
        eyeComfort = json.optBoolean("eyeComfort", false),
        screenTimeout = enumValue(json.optString("screenTimeout"), ReaderScreenTimeout.SYSTEM),
        followSystemBrightness = json.optBoolean("followSystemBrightness", true),
        brightness = json.optDouble("brightness", .5).toFloat(),
        showChapterName = json.optBoolean("showChapterName", true),
        showTimeBattery = json.optBoolean("showTimeBattery", true),
        paragraphSpacingEm = spacingEm(json, "afterEm", "after", 1.0, 0.0),
        letterSpacingEm = json.optDouble("letters", 0.0).toFloat(),
        paragraphIndent = json.optString("indent", ReaderSettings.DEFAULT_INDENT),
        decodeHtmlEntities = json.optBoolean("decode", true),
        fontId = json.optString("font", "system"),
        fontWeight = json.optInt("weight", 400),
        alignment = enumValue(json.optString("alignment"), ReaderTextAlignment.JUSTIFY),
        horizontalMarginPercent = json.optDouble("horizontalPercent", 4.0).toFloat(),
        verticalMarginEm = spacingEm(json, "verticalEm", "vertical", 1.0, 12.0),
        paragraphBeforeDp = json.optDouble("before", 0.0).toFloat(),
        columnMode = enumValue(json.optString("columns"), ReaderColumnMode.AUTO),
        pageTurnEffect = enumValue(json.optString("pageTurn"), ReaderPageTurnEffect.SLIDE),
        pageTurnDurationMs = json.optInt("pageTurnDurationMs", ReaderSettings.DEFAULT_PAGE_TURN_DURATION_MS),
        autoTurnIntervalSeconds = json.optInt(
            "autoTurnInterval",
            ReaderSettings.DEFAULT_AUTO_TURN_INTERVAL_SECONDS,
        ),
        volumeKeyPageTurn = json.optBoolean("volumeKeyPageTurn", true),
        comicDirection = enumValue(json.optString("comicDirection"), ComicReadingDirection.LEFT_TO_RIGHT),
        comicLayout = decodeComicLayout(json),
        comicPageSpacingDp = json.optInt("comicPageSpacingDp", 0),
        comicPreloadPages = json.optInt("comicPreloadPages", 2),
        comicPageMode = enumValue(json.optString("comicPageMode"), ComicPageMode.SINGLE),
        comicCoverAlone = json.optBoolean("comicCoverAlone", true),
        comicSpreadMode = enumValue(json.optString("comicSpreadMode"), ComicSpreadMode.KEEP),
        comicCropBorders = json.optBoolean("comicCropBorders", false),
        comicEnhance = json.optBoolean("comicEnhance", false),
        comicBackgroundMode = enumValue(json.optString("comicBackgroundMode"), ComicBackgroundMode.READER),
        background = json.optJSONObject("background")?.let(::decodeBackground),
    ).normalized()

    fun encodeBackground(background: ReaderBackground): JSONObject = background.normalized().let { value ->
        JSONObject().apply {
            put("id", value.id)
            put("name", value.name)
            put("background", value.backgroundArgb)
            put("text", value.textArgb)
            put("texture", value.texture.name)
            put("image", value.imageId)
            put("mode", value.imageMode.name)
            put("opacity", value.opacity)
            put("x", value.cropX)
            put("y", value.cropY)
            put("zoom", value.zoom)
            put("followAppTheme", value.followAppTheme)
        }
    }

    fun decodeBackground(json: JSONObject) = ReaderBackground(
        id = json.optString("id", "custom"), name = json.optString("name", "自定义背景"),
        backgroundArgb = json.optInt("background", -1), textArgb = json.optInt("text", 0xff333333.toInt()),
        texture = enumValue(json.optString("texture"), ReaderTexture.NONE),
        imageId = json.optString("image").takeIf { it.isNotBlank() },
        imageMode = enumValue(json.optString("mode"), ReaderImageMode.FILL),
        opacity = json.optDouble("opacity", .15).toFloat(),
        cropX = json.optDouble("x", .5).toFloat(), cropY = json.optDouble("y", .5).toFloat(),
        zoom = json.optDouble("zoom", 1.0).toFloat(),
        followAppTheme = json.optBoolean("followAppTheme", false),
    ).normalized()

    private fun spacingEm(json: JSONObject, key: String, oldKey: String, default: Double, oldDefault: Double): Float {
        if (json.has(key)) return json.optDouble(key, default).toFloat()
        val old = json.optDouble(oldKey, oldDefault)
        return if (old ==
            oldDefault
        ) {
            default.toFloat()
        } else {
            (old / json.optDouble("size", 18.0).coerceAtLeast(10.0)).toFloat()
        }
    }

    private fun decodeComicLayout(json: JSONObject): ComicLayoutMode {
        val legacy = enumValue(json.optString("comicLayout"), ComicLayoutMode.HORIZONTAL_PAGED)
        val axis = ComicReadingAxis.entries.firstOrNull { it.name == json.optString("comicAxis") }
        val mode = ComicTurnMode.entries.firstOrNull { it.name == json.optString("comicTurnMode") }
        return if (axis != null && mode != null) comicLayout(axis, mode) else legacy
    }

    private inline fun <reified T : Enum<T>> enumValue(name: String, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback
}
