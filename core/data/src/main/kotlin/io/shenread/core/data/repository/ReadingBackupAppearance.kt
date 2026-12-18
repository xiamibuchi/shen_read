package io.shenread.core.data.repository

import android.net.Uri
import io.shenread.core.datastore.ReaderAppearanceCodec
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import javax.inject.Inject

internal data class ArchivedReadingAppearance(
    val settings: String,
    val followedGlobal: Boolean,
    val fontName: String?,
    val imageName: String?,
)

/** Only the effective profile and its referenced assets travel with this book. */
class ReadingBackupAppearance @Inject constructor(
    private val store: ReaderSettingsStore,
    private val assets: ReaderAppearanceAssets,
) {
    internal suspend fun snapshot(id: BookId, directory: File): ArchivedReadingAppearance {
        val (effective, overridden) = store.snapshot(id)
        val settings = effective.normalized()
        val font = settings.fontId.takeIf(::isReaderAssetId)?.let { hash ->
            requireNotNull(assets.fonts.first().find { it.id == hash }) { "书籍使用的字体已缺失，请先重新选择字体" }
        }
        val image = settings.background?.imageId?.let { hash ->
            requireNotNull(assets.images.first().find { it.id == hash }) { "书籍使用的背景图片已缺失" }
        }
        font?.let { requireNotNull(assets.fontFile(it.id)).copyTo(File(directory, "font-" + it.id + ".font")) }
        image?.let { requireNotNull(assets.imageFile(it.id)).copyTo(File(directory, "background-" + it.id + ".png")) }
        return ArchivedReadingAppearance(
            ReaderAppearanceCodec.encode(settings).toString(),
            !overridden,
            font?.name,
            image?.name,
        )
    }

    internal fun validate(value: ArchivedReadingAppearance, directory: File) {
        val settings = decode(value)
        if (isReaderAssetId(settings.fontId)) {
            val file = File(directory, "font-" + settings.fontId + ".font")
            require(file.isFile && ReadingArchiveFiles.hash(file) == settings.fontId) { "备份字体缺失或内容不符" }
        }
        settings.background?.imageId?.let { id ->
            val file = File(directory, "background-$id.png")
            require(file.isFile && ReadingArchiveFiles.hash(file) == id) { "备份背景图片缺失或内容不符" }
        }
    }

    internal suspend fun restore(id: BookId, value: ArchivedReadingAppearance, directory: File) {
        val settings = decode(value)
        if (isReaderAssetId(settings.fontId)) {
            val available =
                assets.fonts.first().any { it.id == settings.fontId } && assets.fontFile(settings.fontId) != null
            if (!available) {
                assets.importFont(
                    Uri.fromFile(File(directory, "font-" + settings.fontId + ".font")).toString(),
                    value.fontName ?: "备份字体",
                )
            }
        }
        val background = settings.background?.let { original ->
            original.imageId?.let { image ->
                val available = assets.images.first().find { it.id == image && assets.imageFile(image) != null }
                val restored = available ?: assets.importImage(
                    Uri.fromFile(File(directory, "background-$image.png")).toString(),
                    value.imageName ?: "备份背景",
                )
                original.copy(imageId = restored.id)
            } ?: original
        }
        // Reading appearance is global; restoring it no longer creates an inaccessible saved scheme.
        store.followGlobal(id)
        store.update(settings.copy(background = background))
    }

    internal suspend fun clear(id: BookId) {
        store.followGlobal(id)
    }

    internal fun decode(value: ArchivedReadingAppearance): ReaderSettings =
        ReaderAppearanceCodec.decode(JSONObject(value.settings))
}
