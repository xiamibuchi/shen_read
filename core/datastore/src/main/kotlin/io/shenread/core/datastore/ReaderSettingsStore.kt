package io.shenread.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

private val Context.readerDataStore by preferencesDataStore(name = "reader_settings")

/**
 * 阅读设置的持久化。
 *
 * 用 DataStore 而不是 Room：这是少量标量配置，不需要事务与查询；
 * DataStore 自带事务性写入与 Flow 通知，正好匹配「改一处、全局生效」。
 */
@Singleton
class ReaderSettingsStore internal constructor(private val dataStore: DataStore<Preferences>) {
    @Inject constructor(@ApplicationContext context: Context) : this(context.readerDataStore)

    private fun legacy(prefs: Preferences): ReaderSettings = ReaderSettings(
        textSizeSp = prefs[KEY_TEXT_SIZE] ?: ReaderSettings().textSizeSp,
        lineSpacingMultiplier = prefs[KEY_LINE_SPACING] ?: ReaderSettings().lineSpacingMultiplier,
        theme = prefs[KEY_THEME]?.let { runCatching { ReaderTheme.valueOf(it) }.getOrNull() }
            ?: ReaderTheme.PAPER,
        paragraphSpacingEm = prefs[KEY_PARAGRAPH_SPACING] ?: ReaderSettings().paragraphSpacingEm,
        letterSpacingEm = prefs[KEY_LETTER_SPACING] ?: ReaderSettings().letterSpacingEm,
        paragraphIndent = prefs[KEY_INDENT] ?: ReaderSettings.DEFAULT_INDENT,
        decodeHtmlEntities = prefs[KEY_DECODE_ENTITIES] ?: true,
    ).normalized()

    private fun global(prefs: Preferences): ReaderSettings = prefs[KEY_GLOBAL]?.let {
        objectOrEmpty(it).takeIf { value -> value.has("size") }?.let(ReaderAppearanceCodec::decode)
    } ?: if (prefs[KEY_TEXT_SIZE] == null && prefs[KEY_THEME] == null) {
        ReaderSettings(background = ReaderBackgroundPresets.appTheme)
    } else {
        legacy(prefs)
    }

    val settings = dataStore.data.map(::global).distinctUntilChanged()

    fun observeBookOverrides(bookId: BookId): Flow<ReaderSettings> = dataStore.data.map { prefs ->
        ReaderAppearanceCodec.withBookOverrides(global(prefs), prefs[bookOverrideKey(bookId)]?.let(::objectOrEmpty))
    }.distinctUntilChanged()

    fun hasBookOverrides(bookId: BookId): Flow<Boolean> = dataStore.data.map {
        it[bookOverrideKey(bookId)] != null
    }.distinctUntilChanged()

    suspend fun editBookOverrides(bookId: BookId, base: ReaderSettings, updated: ReaderSettings, preset: Boolean) {
        val key = bookOverrideKey(bookId)
        dataStore.edit { prefs ->
            val overrides = objectOrEmpty(prefs[key])
            ReaderAppearanceCodec.editBookOverrides(overrides, base, updated, preset)
            if (overrides.length() > 0) prefs[key] = boundedJson(overrides)
        }
    }

    private fun bookOverrideKey(bookId: BookId) = stringPreferencesKey("book_override_v2:${bookId.value}")

    /** One DataStore read keeps effective settings and their scope consistent during backup. */
    suspend fun snapshot(@Suppress("UNUSED_PARAMETER") bookId: BookId): Pair<ReaderSettings, Boolean> {
        val prefs = dataStore.data.first()
        return global(prefs) to false
    }
    fun observe(bookId: BookId): Flow<ReaderSettings> = dataStore.data.map { prefs ->
        objectOrEmpty(prefs[KEY_BOOKS]).optJSONObject(bookId.value)?.let(ReaderAppearanceCodec::decode) ?: global(prefs)
    }.distinctUntilChanged()
    fun isOverridden(bookId: BookId): Flow<Boolean> = dataStore.data.map {
        objectOrEmpty(it[KEY_BOOKS]).optJSONObject(bookId.value) != null
    }.distinctUntilChanged()
    val backgrounds = dataStore.data.map { prefs ->
        val values = objectOrEmpty(prefs[KEY_BACKGROUNDS])
        values.keys().asSequence().mapNotNull { values.optJSONObject(it)?.let(ReaderAppearanceCodec::decodeBackground) }
            .toList()
    }.distinctUntilChanged()

    suspend fun updateBook(bookId: BookId, settings: ReaderSettings) {
        require(bookId.value.length <= MAX_BOOK_ID_LENGTH) { "图书 ID 过长" }
        dataStore.edit { prefs ->
            val values = objectOrEmpty(prefs[KEY_BOOKS])
            require(values.has(bookId.value) || values.length() < MAX_BOOKS) { "单书排版设置已达 1000 本上限" }
            values.put(bookId.value, ReaderAppearanceCodec.encode(settings))
            prefs[KEY_BOOKS] = boundedJson(values)
        }
    }
    suspend fun followGlobal(bookId: BookId) {
        dataStore.edit { prefs ->
            prefs.remove(bookOverrideKey(bookId))
            val values = objectOrEmpty(prefs[KEY_BOOKS])
            values.remove(bookId.value)
            prefs[KEY_BOOKS] = boundedJson(values)
        }
    }
    suspend fun saveBackground(background: ReaderBackground) {
        val value = background.normalized()
        require(value.id.matches(Regex("[A-Za-z0-9_-]{1,80}"))) { "背景 ID 无效" }
        require(ReaderBackgroundPresets.all.none { it.id == value.id }) { "内置背景不能修改，请另存" }
        dataStore.edit { prefs ->
            val values = objectOrEmpty(prefs[KEY_BACKGROUNDS])
            require(values.has(value.id) || values.length() < MAX_BACKGROUNDS) { "自定义背景已达 64 个上限" }
            values.put(value.id, ReaderAppearanceCodec.encodeBackground(value))
            prefs[KEY_BACKGROUNDS] = boundedJson(values)
            transformProfiles(prefs) { old ->
                if (old.background?.id ==
                    value.id
                ) {
                    old.copy(background = value)
                } else {
                    old
                }
            }
        }
    }
    suspend fun deleteBackground(id: String) {
        dataStore.edit { prefs ->
            val values = objectOrEmpty(prefs[KEY_BACKGROUNDS])
            values.remove(id)
            prefs[KEY_BACKGROUNDS] = boundedJson(values)
            transformProfiles(prefs) { old ->
                if (old.background?.id == id) old.copy(background = ReaderBackgroundPresets.white) else old
            }
        }
    }

    val fonts = dataStore.data.map { prefs ->
        val values = objectOrEmpty(prefs[KEY_FONTS])
        values.keys().asSequence().filter(::isReaderAssetId).mapNotNull { id ->
            val value = values.optJSONObject(id) ?: return@mapNotNull null
            ReaderFontAsset(id, value.optString("name").take(MAX_ASSET_NAME_LENGTH), value.optLong("bytes"))
        }.toList()
    }.distinctUntilChanged()
    val images = dataStore.data.map { prefs ->
        val values = objectOrEmpty(prefs[KEY_IMAGES])
        values.keys().asSequence().filter(::isReaderAssetId).mapNotNull { id ->
            val value = values.optJSONObject(id) ?: return@mapNotNull null
            ReaderImageAsset(
                id,
                value.optString("name").take(MAX_ASSET_NAME_LENGTH),
                value.optLong("bytes"),
                value.optInt("width"),
                value.optInt("height"),
            )
        }.toList()
    }.distinctUntilChanged()
    suspend fun addFont(value: ReaderFontAsset) = addAsset(
        KEY_FONTS,
        value.id,
        JSONObject().apply {
            put("name", value.name)
            put("bytes", value.bytes)
        },
    )
    suspend fun addImage(value: ReaderImageAsset) = addAsset(
        KEY_IMAGES,
        value.id,
        JSONObject().apply {
            put("name", value.name)
            put("bytes", value.bytes)
            put("width", value.width)
            put("height", value.height)
        },
    )
    private suspend fun addAsset(key: Preferences.Key<String>, id: String, value: JSONObject) {
        require(isReaderAssetId(id)) { "资源 ID 无效" }
        dataStore.edit { prefs ->
            val values = objectOrEmpty(prefs[key])
            require(values.has(id) || values.length() < MAX_ASSETS) { "此类阅读资源已达 32 个上限" }
            values.put(id, value)
            prefs[key] = boundedJson(values)
        }
    }
    suspend fun removeAsset(id: String, font: Boolean) {
        dataStore.edit { prefs ->
            val key = if (font) KEY_FONTS else KEY_IMAGES
            val values = objectOrEmpty(prefs[key])
            values.remove(id)
            prefs[key] = boundedJson(values)
            fun clean(value: ReaderSettings) = if (font) {
                if (value.fontId == id) value.copy(fontId = "system") else value
            } else {
                value.copy(background = value.background?.let { if (it.imageId == id) it.copy(imageId = null) else it })
            }
            transformProfiles(prefs, ::clean)
            if (font) removeBookFontOverrides(prefs, id)
            val themes = objectOrEmpty(prefs[KEY_BACKGROUNDS])
            themes.keys().asSequence().toList().forEach { name ->
                val theme = themes.optJSONObject(name)?.let(ReaderAppearanceCodec::decodeBackground)
                if (theme?.imageId ==
                    id
                ) {
                    themes.put(name, ReaderAppearanceCodec.encodeBackground(theme.copy(imageId = null)))
                }
            }
            prefs[KEY_BACKGROUNDS] = boundedJson(themes)
        }
    }
    private fun removeBookFontOverrides(prefs: androidx.datastore.preferences.core.MutablePreferences, id: String) {
        prefs.asMap().keys.filter { it.name.startsWith("book_override_v2:") }.forEach { entry ->
            val profileKey = stringPreferencesKey(entry.name)
            val profile = objectOrEmpty(prefs[profileKey])
            if (profile.optString("font") == id) {
                profile.remove("font")
                if (profile.length() ==
                    0
                ) {
                    prefs.remove(profileKey)
                } else {
                    prefs[profileKey] = boundedJson(profile)
                }
            }
        }
    }

    private fun transformProfiles(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        transform: (ReaderSettings) -> ReaderSettings,
    ) {
        prefs[KEY_GLOBAL] = ReaderAppearanceCodec.encode(transform(global(prefs))).toString()
        val profiles = objectOrEmpty(prefs[KEY_BOOKS])
        profiles.keys().asSequence().toList().forEach { id ->
            profiles.optJSONObject(id)?.let {
                profiles.put(id, ReaderAppearanceCodec.encode(transform(ReaderAppearanceCodec.decode(it))))
            }
        }
        prefs[KEY_BOOKS] = boundedJson(profiles)
    }
    private fun objectOrEmpty(value: String?): JSONObject = if (value == null ||
        value.length > MAX_JSON
    ) {
        JSONObject()
    } else {
        runCatching { JSONObject(value) }.getOrDefault(JSONObject())
    }
    private fun boundedJson(value: JSONObject): String = value.toString().also {
        require(it.length <= MAX_JSON) { "阅读设置数据超过上限" }
    }

    suspend fun update(settings: ReaderSettings) {
        dataStore.edit { prefs ->
            prefs[KEY_GLOBAL] = ReaderAppearanceCodec.encode(settings).toString()
            prefs[KEY_TEXT_SIZE] = settings.textSizeSp
            prefs[KEY_LINE_SPACING] = settings.lineSpacingMultiplier
            prefs[KEY_THEME] = settings.theme.name
            prefs[KEY_PARAGRAPH_SPACING] = settings.paragraphSpacingEm
            prefs[KEY_LETTER_SPACING] = settings.letterSpacingEm
            prefs[KEY_INDENT] = settings.paragraphIndent
            prefs[KEY_DECODE_ENTITIES] = settings.decodeHtmlEntities
        }
    }

    private companion object {
        const val MAX_BOOK_ID_LENGTH = 512
        const val MAX_ASSET_NAME_LENGTH = 80
        const val MAX_BOOKS = 1000
        const val MAX_BACKGROUNDS = 64
        const val MAX_ASSETS = 32
        const val MAX_JSON = 2 * 1024 * 1024
        val KEY_GLOBAL = stringPreferencesKey("reader_appearance_v1")
        val KEY_BOOKS = stringPreferencesKey("reader_book_appearances_v1")
        val KEY_BACKGROUNDS = stringPreferencesKey("reader_backgrounds_v1")
        val KEY_FONTS = stringPreferencesKey("reader_fonts_v1")
        val KEY_IMAGES = stringPreferencesKey("reader_images_v1")
        val KEY_TEXT_SIZE = floatPreferencesKey("reader_text_size")
        val KEY_LINE_SPACING = floatPreferencesKey("reader_line_spacing")
        val KEY_THEME = stringPreferencesKey("reader_theme")
        val KEY_PARAGRAPH_SPACING = floatPreferencesKey("reader_paragraph_spacing")
        val KEY_LETTER_SPACING = floatPreferencesKey("reader_letter_spacing")
        val KEY_INDENT = stringPreferencesKey("reader_paragraph_indent")
        val KEY_DECODE_ENTITIES = booleanPreferencesKey("reader_decode_entities")
    }
}
