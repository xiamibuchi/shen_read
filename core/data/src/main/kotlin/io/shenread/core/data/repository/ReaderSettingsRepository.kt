package io.shenread.core.data.repository

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.datastore.AppearanceSettingsStore
import io.shenread.core.datastore.ReaderSettingsStore
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.AppAppearance
import io.shenread.core.model.settings.AppTheme
import io.shenread.core.model.settings.ReaderBackground
import io.shenread.core.model.settings.ReaderBackgroundPresets
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject
import javax.inject.Singleton

/** 阅读设置存取。 */
interface ReaderSettingsRepository {
    val settings: Flow<ReaderSettings>

    suspend fun update(settings: ReaderSettings)
}

interface ScopedReaderSettingsRepository : ReaderSettingsRepository {
    fun observe(bookId: BookId): Flow<ReaderSettings>
    fun isOverridden(bookId: BookId): Flow<Boolean>
    val backgrounds: Flow<List<ReaderBackground>>
    suspend fun updateBook(bookId: BookId, settings: ReaderSettings)
    suspend fun editBook(bookId: BookId, base: ReaderSettings, settings: ReaderSettings, preset: Boolean)
    suspend fun followGlobal(bookId: BookId)
    suspend fun saveBackground(background: ReaderBackground)
    suspend fun deleteBackground(id: String)
}

@Singleton
class DefaultReaderSettingsRepository @Inject constructor(
    private val store: ReaderSettingsStore,
    appearance: AppearanceSettingsStore,
    @ApplicationContext private val context: Context,
) : ScopedReaderSettingsRepository {

    private val appearanceSettings = appearance.settings
    private val systemDark: Flow<Boolean> = callbackFlow {
        fun readDark() = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                trySend(readDark())
            }
            override fun onLowMemory() = Unit
        }
        context.registerComponentCallbacks(callbacks)
        trySend(readDark())
        awaitClose { context.unregisterComponentCallbacks(callbacks) }
    }.distinctUntilChanged()

    private fun themed(settings: Flow<ReaderSettings>): Flow<ReaderSettings> =
        combine(settings, appearanceSettings, systemDark) { reader, app, system ->
            reader.withAppBackground(app, app.isDark(system), context)
        }.distinctUntilChanged()

    override val settings: Flow<ReaderSettings> = themed(store.settings)

    override suspend fun update(settings: ReaderSettings) = store.update(settings)
    override fun observe(bookId: BookId) = themed(store.observeBookOverrides(bookId))
    override fun isOverridden(bookId: BookId) = store.hasBookOverrides(bookId)
    override val backgrounds get() = store.backgrounds
    override suspend fun updateBook(bookId: BookId, settings: ReaderSettings) = store.updateBook(bookId, settings)
    override suspend fun editBook(bookId: BookId, base: ReaderSettings, settings: ReaderSettings, preset: Boolean) =
        store.editBookOverrides(bookId, base, settings, preset)
    override suspend fun followGlobal(bookId: BookId) = store.followGlobal(bookId)
    override suspend fun saveBackground(background: ReaderBackground) = store.saveBackground(background)
    override suspend fun deleteBackground(id: String) = store.deleteBackground(id)
}

@Suppress("MagicNumber")
internal fun ReaderSettings.withAppBackground(app: AppAppearance, dark: Boolean, context: Context): ReaderSettings {
    if (background?.followAppTheme != true) return this
    val paper = themedPaper(app.theme, dark, context)
    return copy(
        background = ReaderBackgroundPresets.appTheme.copy(
            id = if (dark) "app-theme-dark" else "app-theme",
            backgroundArgb = paper,
            textArgb = if (dark) 0xffe4e2df.toInt() else 0xff25292a.toInt(),
        ),
    )
}

@Suppress("MagicNumber")
private fun themedPaper(theme: AppTheme, dark: Boolean, context: Context): Int = when (theme) {
    AppTheme.SYSTEM -> if (dark) {
        context.getColor(android.R.color.system_neutral1_900)
    } else {
        context.getColor(android.R.color.system_neutral1_10)
    }

    AppTheme.GREEN -> if (dark) 0xff18241d.toInt() else 0xfff2f7ef.toInt()

    AppTheme.BLUE -> if (dark) 0xff17222a.toInt() else 0xfff1f6fa.toInt()

    AppTheme.PURPLE -> if (dark) 0xff211d29.toInt() else 0xfff7f3fa.toInt()

    AppTheme.ROSE -> if (dark) 0xff291d21.toInt() else 0xfffbf2f3.toInt()

    AppTheme.AMBER -> if (dark) 0xff272117.toInt() else 0xfffaf5e9.toInt()

    AppTheme.GRAPHITE -> if (dark) 0xff1c2022.toInt() else 0xfff2f4f4.toInt()
}
