package io.shenread.core.epub

import io.shenread.core.model.settings.*
import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.shared.ExperimentalReadiumApi

@OptIn(ExperimentalReadiumApi::class)
class EpubAppearanceTest {
    @Test fun dayNightChangesPaintWithoutInvalidatingContinuousLayout() {
        val day = ReaderSettings(background = ReaderBackgroundPresets.green)
        val night = day.toggleDayNight()
        assertEquals(day.epubContinuousLayoutSettings(), night.epubContinuousLayoutSettings())
        assertNotEquals(day.epubContinuousContentSettings(), night.epubContinuousContentSettings())
        assertEquals(org.readium.r2.navigator.preferences.Theme.LIGHT, night.toReadiumAppearance().theme)
        assertEquals(day.toReadiumAppearance(), night.toggleDayNight().toReadiumAppearance())
    }

    @Test fun changingBackgroundAssetsDoesNotInvalidateTheUnchangedFontUrl() {
        val font = java.io.File.createTempFile("continuous-font", ".ttf")
        val image = java.io.File.createTempFile("continuous-background", ".png")
        try {
            font.writeBytes(byteArrayOf(0, 1, 0, 0))
            image.writeBytes(byteArrayOf(1))
            val assets = EpubAppearanceAssets()
            val settings = ReaderSettings(
                fontId = "a".repeat(64),
                background = ReaderBackgroundPresets.white.copy(imageId = "b".repeat(64)),
            )
            assets.update(settings, EpubAppearanceResources(font, image))
            val fontUrl = assets.fontUrl
            val imageUrl = assets.imageUrl
            image.appendBytes(byteArrayOf(2))
            assets.update(settings, EpubAppearanceResources(font, image))
            assertEquals(fontUrl, assets.fontUrl)
            assertNotEquals(imageUrl, assets.imageUrl)
            font.appendBytes(byteArrayOf(3))
            assets.update(settings, EpubAppearanceResources(font, image))
            assertNotEquals(fontUrl, assets.fontUrl)
        } finally {
            font.delete()
            image.delete()
        }
    }

    @Test fun readingDisplayControlsNeverInvalidatePagePixelsOrContinuousGeometry() {
        val original = ReaderSettings()
        val display = original.copy(
            eyeComfort = true,
            screenTimeout = ReaderScreenTimeout.ALWAYS,
            followSystemBrightness = false,
            brightness = .2f,
            showChapterName = false,
            showTimeBattery = true,
        )
        assertEquals(original.epubContentSettings(), display.epubContentSettings())
        assertEquals(original.epubContinuousContentSettings(), display.epubContinuousContentSettings())
        assertEquals(original.epubContinuousLayoutSettings(), display.epubContinuousLayoutSettings())
    }

    @Test fun continuousKeysIgnorePaginationAndChromeButKeepTypographyAndPaintSeparate() {
        val initial = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
        val interaction = initial.copy(
            pageTurnDurationMs = 500,
            columnMode = ReaderColumnMode.DOUBLE,
            decodeHtmlEntities = false,
        )
        assertEquals(initial.epubContinuousContentSettings(), interaction.epubContinuousContentSettings())
        val paint = initial.copy(background = ReaderBackgroundPresets.night)
        assertNotEquals(initial.epubContinuousContentSettings(), paint.epubContinuousContentSettings())
        assertEquals(initial.epubContinuousLayoutSettings(), paint.epubContinuousLayoutSettings())
        for (changed in listOf(
            initial.copy(textSizeSp = 24f),
            initial.copy(horizontalMarginPercent = 1.5f),
            initial.copy(verticalMarginEm = 1.5f),
            initial.copy(fontId = "mono"),
            initial.copy(letterSpacingEm = .1f),
        )) {
            assertNotEquals(initial.epubContinuousLayoutSettings(), changed.epubContinuousLayoutSettings())
        }
    }

    @Test fun verticalScrollIsARealReadiumLayoutPreferenceAndFixedPagesDoNotReflow() {
        val scroll = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
        assertEquals(true, scroll.toReadiumAppearance().scroll)
        assertEquals(false, scroll.toReadiumAppearance(reflowable = false).scroll)
        for (effect in ReaderPageTurnEffect.entries.filterNot { it == ReaderPageTurnEffect.SCROLL }) {
            assertEquals(false, scroll.copy(pageTurnEffect = effect).toReadiumAppearance().scroll)
        }
    }

    @Test fun imageZoomKeepsContainAndCoverDifferentForWideAndTallImages() {
        val background = ReaderBackgroundPresets.white.copy(imageMode = ReaderImageMode.FIT, zoom = 2f)
        assertEquals("min(200.0vw,400.0vh) auto", background.epubImageSize(2.0))
        assertEquals("min(200.0vw,100.0vh) auto", background.epubImageSize(.5))
        val filled = background.copy(imageMode = ReaderImageMode.FILL)
        assertEquals("max(200.0vw,400.0vh) auto", filled.epubImageSize(2.0))
        assertEquals("max(200.0vw,100.0vh) auto", filled.epubImageSize(.5))
        assertEquals("contain", background.copy(zoom = 1f).epubImageSize(2.0))
        assertEquals("cover", filled.copy(zoom = 1f).epubImageSize(2.0))
        assertEquals("512.0px auto", background.copy(imageMode = ReaderImageMode.TILE).epubImageSize(2.0))
    }

    @Test fun sdkOwnsGeometryWithoutErasingAuthorTypographyOrAccentColors() {
        val settings = ReaderSettings(
            textSizeSp = 27f, lineSpacingMultiplier = 2f, fontId = "mono", fontWeight = 700,
            letterSpacingEm = .2f, paragraphSpacingEm = 1.5f, paragraphIndent = "",
            alignment = ReaderTextAlignment.END, horizontalMarginPercent = 1f,
            background = ReaderBackgroundPresets.green,
        )
        val actual = settings.toReadiumAppearance()
        assertNull(actual.fontSize)
        assertNull(actual.lineHeight)
        assertNull(actual.fontFamily)
        assertNull(actual.fontWeight)
        assertNull(actual.letterSpacing)
        assertNull(actual.paragraphSpacing)
        assertNull(actual.paragraphIndent)
        assertNull(actual.textAlign)
        assertNull(actual.textColor)
        assertEquals(0.0, actual.pageMargins!!, .0001)
        assertEquals(true, actual.publisherStyles)
        assertEquals(ReaderBackgroundPresets.green.backgroundArgb, actual.backgroundColor?.int)
    }

    @Test fun texturedPaperStartsWithItsBaseColorAndRevealsTheNativeTextureAfterStyling() {
        val paper = ReaderBackgroundPresets.xuan
        val settings = ReaderSettings(background = paper)
        val assets = EpubAppearanceAssets()
        assets.update(settings, EpubAppearanceResources())

        assertEquals(paper.backgroundArgb, settings.toReadiumAppearance().backgroundColor?.int)
        val nativePaper = "html{background-color:transparent!important;background-image:none!important;}"
        assertTrue(assets.css(reflowable = true, nativeBackground = true).endsWith(nativePaper))
    }

    @Test fun generatedPaperUsesOnlyControlledResourceAndFixedLayoutGetsNoInjectedPageStyle() {
        val assets = EpubAppearanceAssets()
        val background = ReaderBackgroundPresets.xuan
        assets.update(ReaderSettings(background = background), EpubAppearanceResources())
        val css = assets.css(reflowable = true)
        assertTrue(css.contains(assets.paperUrl))
        assertTrue(css.contains("background-size:512px 512px"))
        assertTrue(css.contains("body{background-color:transparent"))
        assertFalse(css.contains("file:"))
        assertFalse(css.contains("data:"))
        assertEquals("", assets.css(reflowable = false))
    }

    @Test fun paperStylesDoNotOverrideSpecialParagraphsAndMarginsBelongToViewport() {
        val assets = EpubAppearanceAssets()
        assets.update(ReaderSettings(paragraphBeforeDp = 12f, verticalMarginEm = 1.5f), EpubAppearanceResources())
        assertTrue(assets.css(true).contains("padding-top:0!important"))
        assertTrue(assets.css(true).contains("padding-bottom:0!important"))
        assertFalse(assets.css(true).contains("p{margin-top:"))
        assets.update(ReaderSettings(alignment = ReaderTextAlignment.CENTER), EpubAppearanceResources())
        assertFalse(assets.css(true).contains("body,p{text-align:"))
        assets.update(ReaderSettings(alignment = ReaderTextAlignment.END), EpubAppearanceResources())
        assertFalse(assets.css(true).contains("body,p{text-align:"))
    }
}
