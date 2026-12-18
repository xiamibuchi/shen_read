package io.shenread.feature.reader

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.data.repository.ReaderAppearanceAssets
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderBackgroundPresets
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.toggleDayNight
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
internal class ReaderAppearanceViewModel @Inject constructor(
    private val repository: ReaderSettingsRepository,
    val assets: ReaderAppearanceAssets,
    @ApplicationContext private val context: Context,
    @IoDispatcher private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val writes = Mutex()
    private val scoped = repository as? ScopedReaderSettingsRepository
    val global = repository.settings

    fun isOverridden(book: BookId) = scoped?.isOverridden(book) ?: flowOf(false)

    fun followGlobal(book: BookId, clearComicDefault: suspend () -> Unit) = operate {
        scoped?.followGlobal(book)
        clearComicDefault()
    }

    fun update(base: ReaderSettings, updated: ReaderSettings) = operate {
        repository.update(repository.settings.first().applyAppearanceChanges(base, updated))
    }

    fun updateBook(book: BookId, base: ReaderSettings, updated: ReaderSettings, preset: Boolean) = operate {
        scoped?.editBook(book, base, updated, preset)
        val globalChanges = base.copy(
            theme = updated.theme,
            background = updated.background,
            nightMode = updated.nightMode,
            eyeComfort = updated.eyeComfort,
            screenTimeout = updated.screenTimeout,
            followSystemBrightness = updated.followSystemBrightness,
            brightness = updated.brightness,
            showChapterName = updated.showChapterName,
            showTimeBattery = updated.showTimeBattery,
            decodeHtmlEntities = updated.decodeHtmlEntities,
            comicPreloadPages = updated.comicPreloadPages,
            autoTurnIntervalSeconds = updated.autoTurnIntervalSeconds,
            volumeKeyPageTurn = updated.volumeKeyPageTurn,
        )
        if (base != globalChanges) {
            repository.update(repository.settings.first().applyAppearanceChanges(base, globalChanges))
        }
    }

    fun toggleDayNight() = operate {
        repository.update(repository.settings.first().toggleDayNight())
    }

    fun restoreDefaults() = operate {
        repository.update(ReaderSettings(background = ReaderBackgroundPresets.white))
    }

    fun deleteImage(id: String) = operate { assets.deleteImage(id) }
    fun importImage(uri: Uri) = operate {
        val image = assets.importImage(uri.toString(), displayName(uri, "图片背景"))
        repository.update(
            repository.settings.first().copy(
                background = ReaderBackgroundPresets.white.copy(
                    id = "image-" + image.id.take(IMAGE_ID_PREFIX_LENGTH),
                    name = image.name,
                    imageId = image.id,
                    opacity = CUSTOM_IMAGE_OPACITY,
                ),
                nightMode = false,
            ),
        )
    }

    private suspend fun displayName(uri: Uri, fallback: String): String = withContext(io) {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.take(MAX_DISPLAY_NAME_LENGTH) else null
        } ?: fallback
    }

    // Import/provider errors become visible messages; cancellation still propagates.
    @Suppress("TooGenericExceptionCaught")
    private fun operate(action: suspend () -> Unit) {
        viewModelScope.launch {
            writes.withLock {
                mutableBusy.value = true
                mutableError.value = null
                try {
                    action()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    mutableError.value = error.message ?: "设置暂未保存，请重试"
                } finally {
                    mutableBusy.value = false
                }
            }
        }
    }

    private companion object {
        const val MAX_DISPLAY_NAME_LENGTH = 80
        const val CUSTOM_IMAGE_OPACITY = .3f
        const val IMAGE_ID_PREFIX_LENGTH = 16
    }
}
