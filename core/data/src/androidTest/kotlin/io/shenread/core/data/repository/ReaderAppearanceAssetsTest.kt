package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.settings.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ReaderAppearanceAssetsTest {
    private fun context(): Context {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "appearance-assets-" + UUID.randomUUID()).apply { mkdirs() }
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
    }

    @Test fun imagesAreBoundedDeduplicatedPrivateAndDeletingRemovesReferences() = runBlocking {
        val context = context()
        val store = ReaderSettingsStore(context)
        val assets = ReaderAppearanceAssets(context, store, Dispatchers.IO)
        val source = File(context.filesDir, "source.png")
        val bitmap = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.GREEN)
            source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        val uri = Uri.fromFile(source).toString()
        val imported = assets.importImage(uri, "图片")
        assertEquals(1024, imported.width)
        assertEquals(512, imported.height)
        assertEquals(imported.id, assets.importImage(uri, "同一图片").id)
        assertEquals(1, assets.images.first().size)
        source.delete()
        assertTrue(assets.imageFile(imported.id)!!.isFile)
        assertNull(assets.imageFile("../source.png"))
        store.update(ReaderSettings(background = ReaderBackgroundPresets.white.copy(imageId = imported.id)))
        assets.deleteImage(imported.id)
        assertNull(assets.imageFile(imported.id))
        assertNull(store.settings.first().background!!.imageId)
        assertTrue(assets.images.first().isEmpty())
    }

    @Test fun invalidFontsAndImagesNeverPublishAnAssetOrLeaveDrafts() = runBlocking {
        val context = context()
        val store = ReaderSettingsStore(context)
        val assets = ReaderAppearanceAssets(context, store, Dispatchers.IO)
        val source = File(context.filesDir, "fake.ttf").apply { writeText("this is not a font") }
        try {
            assets.importFont(Uri.fromFile(source).toString(), "bad")
            fail("Invalid font accepted")
        } catch (
            _: IllegalArgumentException,
        ) { }
        try {
            assets.importImage(Uri.fromFile(source).toString(), "bad")
            fail("Invalid image accepted")
        } catch (
            _: Exception,
        ) { }
        assertTrue(assets.fonts.first().isEmpty())
        assertTrue(assets.images.first().isEmpty())
        assertTrue(File(context.filesDir, "reader-appearance").listFiles().orEmpty().isEmpty())
    }

    @Test fun realTtfIsCopiedAndDeduplicatedAndDeletionRestoresSystemFont() = runBlocking {
        val context = context()
        val store = ReaderSettingsStore(context)
        val assets = ReaderAppearanceAssets(context, store, Dispatchers.IO)
        val source = File("/system/fonts").listFiles().orEmpty().first { it.extension == "ttf" }
        val value = assets.importFont(Uri.fromFile(source).toString(), "系统字体副本")
        assertEquals(value.id, assets.importFont(Uri.fromFile(source).toString(), "副本").id)
        assertEquals(1, assets.fonts.first().size)
        assertTrue(assets.fontFile(value.id)!!.isFile)
        assertEquals(source.length(), assets.fontFile(value.id)!!.length())
        store.update(ReaderSettings(fontId = value.id))
        assets.deleteFont(value.id)
        assertEquals("system", store.settings.first().fontId)
        assertNull(assets.fontFile(value.id))
    }
}
