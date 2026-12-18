package io.shenread.feature.reader

import androidx.compose.runtime.*
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.shenread.core.data.repository.ReaderAppearanceAssets
import io.shenread.core.data.repository.ReaderSettingsRepository
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.forReaderWindow
import io.shenread.core.model.settings.horizontalMarginDp
import io.shenread.core.model.settings.normalized
import io.shenread.core.model.settings.resolvedBackground
import io.shenread.core.ui.component.rememberReaderBackgroundPainter
import io.shenread.core.ui.component.rememberResolvedReaderTypeface
import io.shenread.feature.reader.page.ReaderStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

internal fun ReaderSettingsRepository.settingsFor(bookId: BookId) =
    (this as? ScopedReaderSettingsRepository)?.observe(bookId) ?: settings

internal suspend fun ReaderSettingsRepository.updateFor(
    @Suppress("UNUSED_PARAMETER") bookId: BookId,
    updated: ReaderSettings,
) {
    update(updated)
}

/** Auto turn interval is a global reading preference; per-book overrides never pin it. */
internal suspend fun ReaderSettingsRepository.updateAutoTurnInterval(seconds: Int) {
    update(settings.first().copy(autoTurnIntervalSeconds = seconds))
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ReaderAppearanceDependencies {
    fun appearanceAssets(): ReaderAppearanceAssets
}

internal data class ReaderAppearanceFiles(val font: File?, val image: File?, val ready: Boolean)

@Composable
internal fun rememberReaderAppearanceFiles(settings: ReaderSettings): ReaderAppearanceFiles {
    val context = LocalContext.current
    val assets = remember(context) {
        EntryPointAccessors.fromApplication(context, ReaderAppearanceDependencies::class.java).appearanceAssets()
    }
    val fontId = settings.fontId
    val imageId = settings.resolvedBackground().imageId
    val font by produceState<Pair<String, File?>?>(null, fontId) {
        value = fontId to withContext(Dispatchers.IO) { assets.fontFile(fontId) }
    }
    val image by produceState<Pair<String?, File?>?>(null, imageId) {
        value = imageId to withContext(Dispatchers.IO) { imageId?.let(assets::imageFile) }
    }
    return ReaderAppearanceFiles(
        font?.takeIf {
            it.first == fontId
        }?.second,
        image?.takeIf { it.first == imageId }?.second,
        ready = font?.first == fontId && image != null && image?.first == imageId,
    )
}

internal data class ReaderRenderingAppearance(val style: ReaderStyle, val background: Painter, val ready: Boolean)

@Composable
internal fun rememberReaderRendering(settings: ReaderSettings): ReaderRenderingAppearance {
    val safe = settings.forReaderWindow(LocalConfiguration.current.smallestScreenWidthDp).normalized()
    val files = rememberReaderAppearanceFiles(safe)
    val resolvedTypeface = rememberResolvedReaderTypeface(safe.fontId, safe.fontWeight, files.font?.path)
    val typeface = resolvedTypeface.typeface
    val displayDensity = LocalDensity.current
    val density = displayDensity.density
    val emPixels = android.util.TypedValue.applyDimension(
        android.util.TypedValue.COMPLEX_UNIT_SP,
        safe.textSizeSp,
        LocalContext.current.resources.displayMetrics,
    )
    val horizontalMargin = LocalWindowInfo.current.containerSize.let {
        safe.horizontalMarginDp(it.width, it.height, density)
    }
    val background = safe.resolvedBackground()
    val painter = rememberReaderBackgroundPainter(background, files.image?.path)
    val style = remember(safe, typeface, displayDensity, horizontalMargin) {
        ReaderStyle(
            textSizeSp = safe.textSizeSp,
            lineSpacingMultiplier = safe.lineSpacingMultiplier,
            letterSpacingEm = safe.letterSpacingEm,
            paragraphIndent = safe.paragraphIndent,
            paragraphBeforePx = safe.paragraphBeforeDp * density,
            paragraphAfterPx = safe.paragraphSpacingEm * emPixels,
            alignment = safe.alignment,
            typeface = typeface,
            horizontalMarginDp = horizontalMargin,
            verticalMarginDp = safe.verticalMarginEm * emPixels / density,
            textColorArgb = background.textArgb,
            backgroundColorArgb = background.backgroundArgb,
            pageTurnEffect = safe.pageTurnEffect,
            pageTurnDurationMs = safe.pageTurnDurationMs,
            columnMode = safe.columnMode,
        )
    }
    return ReaderRenderingAppearance(style, painter, files.ready && resolvedTypeface.ready)
}
