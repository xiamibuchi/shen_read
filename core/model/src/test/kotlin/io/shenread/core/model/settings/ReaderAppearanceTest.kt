package io.shenread.core.model.settings

import org.junit.Assert.*
import org.junit.Test

class ReaderAppearanceTest {
    @Test fun comicAxisAndTurnModeChangeIndependently() {
        ComicReadingAxis.entries.forEach { axis ->
            ComicTurnMode.entries.forEach { mode ->
                val value = ReaderSettings().withComicAxis(axis).withComicTurnMode(mode)
                assertEquals(axis, value.comicLayout.axis)
                assertEquals(mode, value.comicLayout.turnMode)
                assertEquals(mode, value.withComicAxis(ComicReadingAxis.VERTICAL).comicLayout.turnMode)
                assertEquals(axis, value.withComicTurnMode(ComicTurnMode.PAGED).comicLayout.axis)
            }
        }
    }

    @Test fun legacyWebtoonBecomesZeroGapContinuousWhileCustomGapsSurvive() {
        val migrated = ReaderSettings(comicLayout = ComicLayoutMode.WEBTOON, comicPageSpacingDp = 24).normalized()
        assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, migrated.comicLayout)
        assertEquals(0, migrated.comicPageSpacingDp)
        val custom = migrated.copy(comicPageSpacingDp = 16).normalized()
        assertEquals(16, custom.comicPageSpacingDp)
        assertEquals(custom, custom.normalized())
    }

    @Test fun transitionDurationIsBoundedWithoutChangingContinuousReadingOrTypography() {
        val value = ReaderSettings(
            pageTurnEffect = ReaderPageTurnEffect.SCROLL,
            pageTurnDurationMs = Int.MAX_VALUE,
            fontWeight = 700,
            textSizeSp = 24f,
        ).normalized()
        assertEquals(ReaderSettings.MAX_PAGE_TURN_DURATION_MS, value.pageTurnDurationMs)
        assertEquals(ReaderPageTurnEffect.SCROLL, value.pageTurnEffect)
        assertEquals(700, value.fontWeight)
        assertEquals(24f, value.textSizeSp)
        assertEquals(
            ReaderSettings.MIN_PAGE_TURN_DURATION_MS,
            value.copy(pageTurnDurationMs = -1).normalized().pageTurnDurationMs,
        )
    }

    @Test fun legacyThemesRetainTheirOriginalColoursAndNewWhiteIsExplicit() {
        assertEquals(0xfff6f1e7.toInt(), ReaderSettings().resolvedBackground().backgroundArgb)
        assertEquals(ReaderBackgroundPresets.yellow, ReaderSettings(theme = ReaderTheme.SEPIA).resolvedBackground())
        assertEquals(ReaderBackgroundPresets.night, ReaderSettings(theme = ReaderTheme.DARK).resolvedBackground())
        assertEquals(-1, ReaderSettings(background = ReaderBackgroundPresets.white).resolvedBackground().backgroundArgb)
        assertEquals(7, ReaderBackgroundPresets.all.map { it.id }.distinct().size)
    }

    @Test fun corruptAndUnboundedPreferencesBecomeSafeFiniteValues() {
        val value = ReaderSettings(
            textSizeSp = Float.NaN,
            lineSpacingMultiplier = Float.POSITIVE_INFINITY,
            fontId = "../../private.ttf",
            fontWeight = 9999,
            paragraphIndent = "malicious",
            horizontalMarginPercent = -200f,
            paragraphBeforeDp = 100f,
            background = ReaderBackgroundPresets.white.copy(imageId = "../bad", opacity = Float.NaN, zoom = -1f),
        ).normalized()
        assertEquals(18f, value.textSizeSp)
        assertEquals(1.6f, value.lineSpacingMultiplier)
        assertEquals("system", value.fontId)
        assertEquals(900, value.fontWeight)
        assertEquals(0f, value.horizontalMarginPercent)
        assertEquals(0f, value.paragraphBeforeDp)
        assertNull(value.background!!.imageId)
        assertEquals(.15f, value.background!!.opacity)
        assertEquals(1f, value.background!!.zoom)
    }

    @Test fun savedPaperPresetsUseTheSofterTextureOpacity() {
        assertEquals(listOf("xuan", "parchment"), ReaderBackgroundPresets.textured.map { it.id })
        ReaderBackgroundPresets.textured.forEach { preset ->
            assertEquals(.2f, preset.opacity, 0f)
            val oldSelection = preset.copy(opacity = 1f)
            assertEquals(preset, ReaderSettings(background = oldSelection).resolvedBackground())
            val customImage = oldSelection.copy(imageId = "a".repeat(64))
            assertEquals(customImage, ReaderSettings(background = customImage).resolvedBackground())
        }
    }

    @Test fun assetIdentityRejectsPathsAndKeepsOnlyContentHashes() {
        assertTrue(isReaderAssetId("abcdef0123456789".repeat(4)))
        assertFalse(isReaderAssetId("abcdef0123456789".repeat(4).uppercase()))
        assertFalse(isReaderAssetId("../" + "a".repeat(61)))
        assertEquals("serif", ReaderSettings(fontId = "serif").normalized().fontId)
    }
}
