package io.shenread.core.data.repository

import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.datastore.ReaderAppearanceCodec
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReadingBackupAppearanceTest {
    @Test fun explicitlyRestoredAppearanceAppliesGloballyWithoutCreatingBookOverrides() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = ReaderSettingsStore(context)
        val original = store.settings.first()
        val id = BookId("appearance-backup-fixture")
        val assets = ReaderAppearanceAssets(context, store, Dispatchers.IO)
        val backup = ReadingBackupAppearance(store, assets)
        val restored =
            ReaderSettings(textSizeSp = 27f, useDefaultTextSize = false, background = ReaderBackgroundPresets.parchment)
        val archive = ArchivedReadingAppearance(ReaderAppearanceCodec.encode(restored).toString(), true, null, null)
        try {
            backup.restore(id, archive, context.cacheDir)
            assertEquals(restored, store.settings.first())
            assertFalse(store.isOverridden(id).first())
            backup.restore(id, archive, context.cacheDir)
            assertEquals(restored, store.settings.first())
            store.updateBook(id, ReaderSettings(textSizeSp = 31f))
            val snapshot = backup.snapshot(id, context.cacheDir)
            assertTrue(snapshot.followedGlobal)
            assertEquals(restored, ReaderAppearanceCodec.decode(org.json.JSONObject(snapshot.settings)))
            backup.clear(id)
            assertEquals(restored, store.settings.first())
        } finally {
            backup.clear(id)
            store.update(original)
        }
    }
}
