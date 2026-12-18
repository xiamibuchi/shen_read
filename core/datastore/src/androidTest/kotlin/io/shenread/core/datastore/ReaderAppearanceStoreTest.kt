package io.shenread.core.datastore

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ReaderAppearanceStoreTest {
    @Test fun bookOverridesKeepUneditedFieldsLiveAndIgnoreLegacySnapshots() = runBlocking {
        val context = context()
        val first = store(context)
        val book = BookId("book-local")
        val another = BookId("another")
        val global = ReaderSettings()
        first.update(global)
        first.updateBook(book, global.copy(textSizeSp = 37f))
        assertFalse(first.hasBookOverrides(book).first())
        first.editBookOverrides(book, global, global.copy(textSizeSp = 28f, useDefaultTextSize = false), false)
        first.update(global.copy(lineSpacingMultiplier = 2f, brightness = .7f))
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        val reopened = store(context)
        val local = reopened.observeBookOverrides(book).first()
        assertEquals(28f, local.textSizeSp, 0f)
        assertEquals(2f, local.lineSpacingMultiplier, 0f)
        assertEquals(.7f, local.brightness, 0f)
        assertEquals(18f, reopened.observeBookOverrides(another).first().textSizeSp, 0f)
        reopened.followGlobal(book)
        assertFalse(reopened.hasBookOverrides(book).first())
        assertEquals(reopened.settings.first(), reopened.observeBookOverrides(book).first())
    }

    @Test fun webtoonPresetPinsLayoutAndZeroSpacingWithoutChangingTheGlobalDefault() = runBlocking {
        val store = store(context())
        val book = BookId("comic")
        val global = ReaderSettings()
        store.update(global)
        store.editBookOverrides(book, global, global.copy(comicLayout = ComicLayoutMode.CONTINUOUS_PAGES), true)
        val changedDefault = global.copy(
            comicLayout = ComicLayoutMode.HORIZONTAL_CONTINUOUS,
            comicDirection = ComicReadingDirection.RIGHT_TO_LEFT,
            comicPageSpacingDp = 16,
        )
        store.update(changedDefault)
        val local = store.observeBookOverrides(book).first()
        assertEquals(ComicLayoutMode.CONTINUOUS_PAGES, local.comicLayout)
        assertEquals(changedDefault.comicDirection, local.comicDirection)
        assertEquals(0, local.comicPageSpacingDp)
        assertEquals(changedDefault, store.settings.first())
    }

    @Test fun brightnessDefaultsNormalizesAndSurvivesStoreReopening() = runBlocking {
        val defaults = ReaderAppearanceCodec.decode(JSONObject())
        assertTrue(defaults.followSystemBrightness)
        assertEquals(.5f, defaults.brightness, 0f)
        assertEquals(.01f, ReaderAppearanceCodec.decode(JSONObject().put("brightness", -10)).brightness, 0f)
        assertEquals(1f, ReaderAppearanceCodec.decode(JSONObject().put("brightness", 10)).brightness, 0f)
        val context = context()
        val first = store(context)
        val value = ReaderSettings(followSystemBrightness = false, brightness = .28f)
        first.update(value)
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        assertEquals(value, store(context).settings.first())
    }

    @Test fun manualPhoneSizedTextRemainsManualAfterStoreReopeningOnATablet() = runBlocking {
        val context = context()
        val first = store(context)
        val manual = ReaderSettings(textSizeSp = 18f, useDefaultTextSize = false)
        first.update(manual)
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        val reopened = store(context)
        assertEquals(manual, reopened.settings.first())
        assertEquals(18f, reopened.settings.first().forReaderWindow(692).textSizeSp, 0f)
        assertEquals(22f, ReaderAppearanceCodec.decode(JSONObject()).forReaderWindow(692).textSizeSp, 0f)
    }

    @Test fun nightModeAndOriginalDayBackgroundSurviveStoreReopeningInBothScopes() = runBlocking {
        assertFalse(ReaderAppearanceCodec.decode(JSONObject()).nightMode)
        val context = context()
        val first = store(context)
        val book = BookId("night-mode-book")
        val global = ReaderSettings(background = ReaderBackgroundPresets.green.copy(imageId = "a".repeat(64)))
        val local = ReaderSettings(background = ReaderBackgroundPresets.yellow, textSizeSp = 24f)
        first.update(global.toggleDayNight())
        first.updateBook(book, local.toggleDayNight())
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        val reopened = store(context)
        assertTrue(reopened.settings.first().isNightReading())
        assertTrue(reopened.observe(book).first().isNightReading())
        assertEquals(global, reopened.settings.first().toggleDayNight())
        assertEquals(local, reopened.observe(book).first().toggleDayNight())
    }

    @Test fun removedSimulationFallsBackWithoutLosingTypographyAndCapsOldTiming() {
        val value = ReaderAppearanceCodec.decode(
            JSONObject().put("pageTurn", "SIMULATION").put("size", 24).put("pageTurnDurationMs", 600),
        )
        assertEquals(ReaderPageTurnEffect.SLIDE, value.pageTurnEffect)
        assertEquals(24f, value.textSizeSp, 0f)
        assertEquals(200, value.pageTurnDurationMs)
        assertEquals(
            ReaderPageTurnEffect.SLIDE,
            ReaderAppearanceCodec.decode(ReaderAppearanceCodec.encode(value)).pageTurnEffect,
        )
    }

    @Test fun obsoleteStatusBarPreferenceIsIgnoredAndNoLongerWritten() {
        val defaults = ReaderAppearanceCodec.decode(JSONObject())
        assertEquals(1f, defaults.verticalMarginEm, 0f)
        val obsolete = ReaderAppearanceCodec.decode(JSONObject().put("showStatusBar", true))
        assertEquals(defaults, obsolete)
        assertFalse(ReaderAppearanceCodec.encode(obsolete).has("showStatusBar"))
    }

    @Test fun pageTurnSchemaDefaultsUnknownValuesAndRoundTripsEveryEffect() {
        assertEquals(ReaderPageTurnEffect.SLIDE, ReaderAppearanceCodec.decode(JSONObject()).pageTurnEffect)
        assertEquals(
            ReaderSettings.DEFAULT_PAGE_TURN_DURATION_MS,
            ReaderAppearanceCodec.decode(JSONObject()).pageTurnDurationMs,
        )
        val unknown = ReaderAppearanceCodec.decode(JSONObject().put("pageTurn", "future"))
        assertEquals(ReaderPageTurnEffect.SLIDE, unknown.pageTurnEffect)
        ReaderPageTurnEffect.entries.forEach { effect ->
            val value = ReaderSettings(pageTurnEffect = effect, pageTurnDurationMs = 420, fontWeight = 700)
            assertEquals(value.normalized(), ReaderAppearanceCodec.decode(ReaderAppearanceCodec.encode(value)))
        }
        val invalid = ReaderAppearanceCodec.decode(JSONObject().put("pageTurnDurationMs", -100))
        assertEquals(ReaderSettings.MIN_PAGE_TURN_DURATION_MS, invalid.pageTurnDurationMs)
    }

    @Test fun pageTurnAndBookScopeSurviveStoreReopeningAndThemeEdits() = runBlocking {
        val context = context()
        val first = store(context)
        val book = BookId("scrolling-book")
        first.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.FADE, pageTurnDurationMs = 350))
        val paper = ReaderBackgroundPresets.green.copy(id = "my-paper")
        first.saveBackground(paper)
        first.updateBook(
            book,
            ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL, pageTurnDurationMs = 500, background = paper),
        )
        first.saveBackground(paper.copy(name = "changed"))
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        val reopened = store(context)
        assertEquals(ReaderPageTurnEffect.FADE, reopened.settings.first().pageTurnEffect)
        assertEquals(200, reopened.settings.first().pageTurnDurationMs)
        assertEquals(ReaderPageTurnEffect.SCROLL, reopened.observe(book).first().pageTurnEffect)
        assertEquals(200, reopened.observe(book).first().pageTurnDurationMs)
        assertEquals("changed", reopened.observe(book).first().background!!.name)
        reopened.followGlobal(book)
        assertEquals(reopened.settings.first(), reopened.observe(book).first())
    }

    @Test fun globalSettingsSurviveRestartAndDeletedImageReferencesAreCleared() = runBlocking {
        val context = context()
        val store = store(context)
        val id = "c".repeat(64)
        val settings = ReaderSettings(
            textSizeSp = 25f,
            useDefaultTextSize = false,
            background = ReaderBackgroundPresets.xuan.copy(imageId = id),
        )
        store.addImage(ReaderImageAsset(id, "自定义图片", 100, 10, 10))
        store.update(settings)
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        val reopened = store(context)
        assertEquals(settings, reopened.settings.first())
        reopened.removeAsset(id, false)
        val cleaned = reopened.settings.first()
        assertNull(cleaned.background!!.imageId)
        reopened.update(cleaned)
        assertEquals(25f, reopened.settings.first().textSizeSp, 0f)
        assertEquals(cleaned, reopened.settings.first())
    }

    @Test fun emDefaultsAndOldAbsoluteSpacingDecode() {
        val defaults = ReaderAppearanceCodec.decode(JSONObject())
        assertEquals(1.0f, defaults.paragraphSpacingEm, 0f)
        assertEquals(4f, defaults.horizontalMarginPercent, 0f)
        assertEquals(1f, defaults.verticalMarginEm, 0f)
        val old = ReaderAppearanceCodec.decode(
            JSONObject().put("size", 20).put("after", 30).put("horizontal", 40).put("vertical", 20),
        )
        assertEquals(1.5f, old.paragraphSpacingEm, 0f)
        assertEquals(4f, old.horizontalMarginPercent, 0f)
        assertEquals(1f, old.verticalMarginEm, 0f)
        assertEquals(old, ReaderAppearanceCodec.decode(ReaderAppearanceCodec.encode(old)))
    }

    @Test fun readerDisplayDefaultsAndSavedChoicesSurviveStoreReopening() = runBlocking {
        val defaults = ReaderAppearanceCodec.decode(JSONObject())
        assertTrue(defaults.showChapterName)
        assertTrue(defaults.showTimeBattery)
        assertFalse(defaults.eyeComfort)
        assertEquals(ReaderScreenTimeout.SYSTEM, defaults.screenTimeout)
        val context = context()
        val first = store(context)
        val value = defaults.copy(
            showChapterName = false,
            showTimeBattery = true,
            eyeComfort = true,
            screenTimeout = ReaderScreenTimeout.FIVE_MINUTES,
        )
        first.update(value)
        scopes.last().coroutineContext[Job]!!.cancelAndJoin()
        assertEquals(value, store(context).settings.first())
        assertEquals(
            ReaderScreenTimeout.SYSTEM,
            ReaderAppearanceCodec.decode(JSONObject().put("screenTimeout", "future")).screenTimeout,
        )
    }

    private val scopes = mutableListOf<CoroutineScope>()

    @After fun closeStores() = runBlocking {
        scopes.forEach { it.coroutineContext[Job]!!.cancelAndJoin() }
    }

    // The preferencesDataStore property delegate caches its first instance even across ContextWrappers.
    // Inject an independently scoped DataStore so every fixture really reads its own file.
    private fun store(context: Context = context()): ReaderSettingsStore {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also(scopes::add)
        return ReaderSettingsStore(
            PreferenceDataStoreFactory.create(scope = scope) { context.preferencesDataStoreFile("reader_settings") },
        )
    }

    private fun context(): Context {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "appearance-store-" + UUID.randomUUID()).apply { mkdirs() }
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
    }

    @Test fun globalBookOverrideAndFollowingGlobalAreAtomicAndIndependent() = runBlocking {
        val store = store()
        val a = BookId("one")
        val b = BookId("two")
        assertEquals(ReaderBackgroundPresets.appTheme, store.settings.first().background)
        store.update(store.settings.first())
        assertTrue(store.settings.first().background!!.followAppTheme)
        store.updateBook(a, ReaderSettings(textSizeSp = 28f, fontId = "serif"))
        store.update(ReaderSettings(textSizeSp = 20f, background = ReaderBackgroundPresets.green))
        assertEquals(28f, store.observe(a).first().textSizeSp)
        assertEquals(20f, store.observe(b).first().textSizeSp)
        assertTrue(store.isOverridden(a).first())
        store.followGlobal(a)
        assertFalse(store.isOverridden(a).first())
        assertEquals(store.settings.first(), store.observe(a).first())
    }

    @Test fun removingAssetsAndThemesClearsEveryProfileReference() = runBlocking {
        val store = store()
        val id = "a".repeat(64)
        val theme = ReaderBackgroundPresets.gray.copy(id = "custom-test", imageId = id)
        store.saveBackground(theme)
        store.addImage(ReaderImageAsset(id, "image", 100, 10, 10))
        store.addFont(ReaderFontAsset(id, "font", 100))
        val settings = ReaderSettings(fontId = id, background = theme)
        val book = BookId("book")
        store.update(settings)
        store.updateBook(book, settings)
        store.removeAsset(id, true)
        assertEquals("system", store.observe(book).first().fontId)
        assertEquals(id, store.settings.first().background!!.imageId)
        store.removeAsset(id, false)
        assertNull(store.observe(book).first().background!!.imageId)
        assertNull(store.backgrounds.first().single().imageId)
        store.deleteBackground(theme.id)
        assertEquals(ReaderBackgroundPresets.white, store.settings.first().background)
        assertEquals(ReaderBackgroundPresets.white, store.observe(book).first().background)
    }

    @Test fun legacyThemeMigratesWithoutChangingPaperAndMalformedProfileFallsBack() = runBlocking {
        val context = context()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val legacy = PreferenceDataStoreFactory.create(scope = scope) {
            context.preferencesDataStoreFile("reader_settings")
        }
        legacy.edit {
            it[stringPreferencesKey("reader_theme")] = "PAPER"
            it[stringPreferencesKey("reader_appearance_v1")] = "broken json"
        }
        scope.coroutineContext[Job]!!.cancelAndJoin()
        val store = store(context)
        assertEquals(0xfff6f1e7.toInt(), store.settings.first().resolvedBackground().backgroundArgb)
        val decoded = ReaderAppearanceCodec.decode(
            JSONObject("{\"size\":9999,\"font\":\"../bad\",\"alignment\":\"unknown\"}"),
        )
        assertEquals(40f, decoded.textSizeSp)
        assertEquals("system", decoded.fontId)
        assertEquals(ReaderTextAlignment.JUSTIFY, decoded.alignment)
    }
}
