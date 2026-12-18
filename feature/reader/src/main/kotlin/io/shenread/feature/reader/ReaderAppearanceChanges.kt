package io.shenread.feature.reader

import io.shenread.core.model.settings.ComicLayoutMode
import io.shenread.core.model.settings.ReaderBackground
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.axis
import io.shenread.core.model.settings.comicLayout
import io.shenread.core.model.settings.resolvedBackground
import io.shenread.core.model.settings.turnMode

private fun mergeComicLayout(
    base: ComicLayoutMode,
    updated: ComicLayoutMode,
    current: ComicLayoutMode,
): ComicLayoutMode {
    if (current == base || base == updated) return edited(base, updated, current)
    return comicLayout(
        edited(base.axis, updated.axis, current.axis),
        edited(base.turnMode, updated.turnMode, current.turnMode),
    )
}

/** Apply only fields edited by this UI event, preserving preceding queued edits. */
internal fun ReaderSettings.applyAppearanceChanges(base: ReaderSettings, updated: ReaderSettings): ReaderSettings =
    copy(
        textSizeSp = if (base.useDefaultTextSize && !updated.useDefaultTextSize) {
            updated.textSizeSp
        } else {
            edited(base.textSizeSp, updated.textSizeSp, textSizeSp)
        },
        useDefaultTextSize = edited(base.useDefaultTextSize, updated.useDefaultTextSize, useDefaultTextSize),
        lineSpacingMultiplier = edited(
            base.lineSpacingMultiplier,
            updated.lineSpacingMultiplier,
            lineSpacingMultiplier,
        ),
        theme = edited(base.theme, updated.theme, theme),
        nightMode = if (base.background != updated.background || base.theme != updated.theme) {
            false
        } else {
            edited(base.nightMode, updated.nightMode, nightMode)
        },
        paragraphSpacingEm = edited(base.paragraphSpacingEm, updated.paragraphSpacingEm, paragraphSpacingEm),
        letterSpacingEm = edited(base.letterSpacingEm, updated.letterSpacingEm, letterSpacingEm),
        paragraphIndent = edited(base.paragraphIndent, updated.paragraphIndent, paragraphIndent),
        eyeComfort = edited(base.eyeComfort, updated.eyeComfort, eyeComfort),
        screenTimeout = edited(base.screenTimeout, updated.screenTimeout, screenTimeout),
        followSystemBrightness = edited(
            base.followSystemBrightness,
            updated.followSystemBrightness,
            followSystemBrightness,
        ),
        brightness = edited(base.brightness, updated.brightness, brightness),
        showChapterName = edited(base.showChapterName, updated.showChapterName, showChapterName),
        showTimeBattery = edited(base.showTimeBattery, updated.showTimeBattery, showTimeBattery),
        decodeHtmlEntities = edited(base.decodeHtmlEntities, updated.decodeHtmlEntities, decodeHtmlEntities),
        fontId = edited(base.fontId, updated.fontId, fontId),
        fontWeight = edited(base.fontWeight, updated.fontWeight, fontWeight),
        alignment = edited(base.alignment, updated.alignment, alignment),
        horizontalMarginPercent = edited(
            base.horizontalMarginPercent,
            updated.horizontalMarginPercent,
            horizontalMarginPercent,
        ),
        verticalMarginEm = edited(base.verticalMarginEm, updated.verticalMarginEm, verticalMarginEm),
        paragraphBeforeDp = edited(base.paragraphBeforeDp, updated.paragraphBeforeDp, paragraphBeforeDp),
        columnMode = edited(base.columnMode, updated.columnMode, columnMode),
        pageTurnEffect = edited(base.pageTurnEffect, updated.pageTurnEffect, pageTurnEffect),
        pageTurnDurationMs = edited(base.pageTurnDurationMs, updated.pageTurnDurationMs, pageTurnDurationMs),
        autoTurnIntervalSeconds = edited(
            base.autoTurnIntervalSeconds,
            updated.autoTurnIntervalSeconds,
            autoTurnIntervalSeconds,
        ),
        volumeKeyPageTurn = edited(base.volumeKeyPageTurn, updated.volumeKeyPageTurn, volumeKeyPageTurn),
        comicDirection = edited(base.comicDirection, updated.comicDirection, comicDirection),
        comicLayout = mergeComicLayout(base.comicLayout, updated.comicLayout, comicLayout),
        comicPageSpacingDp = edited(base.comicPageSpacingDp, updated.comicPageSpacingDp, comicPageSpacingDp),
        comicPreloadPages = edited(base.comicPreloadPages, updated.comicPreloadPages, comicPreloadPages),
        comicPageMode = edited(base.comicPageMode, updated.comicPageMode, comicPageMode),
        comicCoverAlone = edited(base.comicCoverAlone, updated.comicCoverAlone, comicCoverAlone),
        comicSpreadMode = edited(base.comicSpreadMode, updated.comicSpreadMode, comicSpreadMode),
        comicCropBorders = edited(base.comicCropBorders, updated.comicCropBorders, comicCropBorders),
        comicEnhance = edited(base.comicEnhance, updated.comicEnhance, comicEnhance),
        comicBackgroundMode = edited(base.comicBackgroundMode, updated.comicBackgroundMode, comicBackgroundMode),
        background = when {
            base.background == updated.background -> background

            updated.background == null -> null

            else -> resolvedBackground().applyBackgroundChanges(
                base.resolvedBackground(),
                requireNotNull(updated.background),
            )
        },
    )

private fun ReaderBackground.applyBackgroundChanges(
    base: ReaderBackground,
    updated: ReaderBackground,
): ReaderBackground {
    // Selecting another preset/image deliberately replaces its entire background configuration.
    if (base.id != updated.id) return updated
    return copy(
        name = edited(base.name, updated.name, name),
        backgroundArgb = edited(base.backgroundArgb, updated.backgroundArgb, backgroundArgb),
        textArgb = edited(base.textArgb, updated.textArgb, textArgb),
        texture = edited(base.texture, updated.texture, texture),
        imageId = edited(base.imageId, updated.imageId, imageId),
        imageMode = edited(base.imageMode, updated.imageMode, imageMode),
        followAppTheme = edited(base.followAppTheme, updated.followAppTheme, followAppTheme),
        opacity = edited(base.opacity, updated.opacity, opacity),
        cropX = edited(base.cropX, updated.cropX, cropX),
        cropY = edited(base.cropY, updated.cropY, cropY),
        zoom = edited(base.zoom, updated.zoom, zoom),
    )
}

private fun <T> edited(base: T, updated: T, latest: T): T = if (base != updated) updated else latest
