package io.shenread.core.datastore

import io.shenread.core.model.settings.*
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicSettingsCodecTest {
    @Test fun independentAxisAndTurnModeRoundTripWithLegacyFallback() {
        ComicReadingAxis.entries.forEach { axis ->
            ComicTurnMode.entries.forEach { mode ->
                val settings = ReaderSettings(comicPageSpacingDp = 16).withComicAxis(axis).withComicTurnMode(mode)
                val json = ReaderAppearanceCodec.encode(settings)
                assertEquals(axis.name, json.getString("comicAxis"))
                assertEquals(mode.name, json.getString("comicTurnMode"))
                assertEquals(settings, ReaderAppearanceCodec.decode(json))
            }
        }
        val legacy = JSONObject("""{"comicLayout":"VERTICAL_PAGED","comicAxis":"FUTURE"}""")
        assertEquals(ComicLayoutMode.VERTICAL_PAGED, ReaderAppearanceCodec.decode(legacy).comicLayout)
    }

    @Test fun legacyWebtoonJsonAndNewContinuousGapsUseOneLayout() {
        val legacy = ReaderAppearanceCodec.decode(JSONObject("""{"comicLayout":"WEBTOON","comicPageSpacingDp":24}"""))
        assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, legacy.comicLayout)
        assertEquals(0, legacy.comicPageSpacingDp)
        val custom = legacy.copy(comicPageSpacingDp = 16)
        assertEquals(custom, ReaderAppearanceCodec.decode(ReaderAppearanceCodec.encode(custom)))
    }

    @Test fun allComicPresentationSettingsRoundTrip() {
        val settings = ReaderSettings(
            comicDirection = ComicReadingDirection.RIGHT_TO_LEFT,
            comicLayout = ComicLayoutMode.VERTICAL_PAGED,
            comicPageMode = ComicPageMode.DOUBLE,
            comicCoverAlone = false,
            comicSpreadMode = ComicSpreadMode.SPLIT,
            comicCropBorders = true,
            comicEnhance = true,
            comicBackgroundMode = ComicBackgroundMode.FOLLOW_PAGE,
        )
        assertEquals(settings.normalized(), ReaderAppearanceCodec.decode(ReaderAppearanceCodec.encode(settings)))
    }

    @Test fun oldAndUnknownSettingsUseConservativeDefaults() {
        listOf(JSONObject(), JSONObject("""{"comicPageMode":"FUTURE","comicSpreadMode":"FUTURE"}""")).forEach {
            val settings = ReaderAppearanceCodec.decode(it)
            assertEquals(ComicPageMode.SINGLE, settings.comicPageMode)
            assertEquals(ComicSpreadMode.KEEP, settings.comicSpreadMode)
            assertEquals(true, settings.comicCoverAlone)
            assertEquals(false, settings.comicCropBorders)
            assertEquals(false, settings.comicEnhance)
            assertEquals(ComicBackgroundMode.READER, settings.comicBackgroundMode)
        }
    }
}
