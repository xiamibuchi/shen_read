package io.shenread.core.designsystem.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalTonalElevationEnabled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.shenread.core.model.settings.AppTheme

private fun materialColors(colors: ShenSemanticColors, dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val inverse = if (dark) LightSemanticColors else DarkSemanticColors
    return base.copy(
        primary = colors.primary, onPrimary = colors.onPrimary,
        primaryContainer = colors.primarySoft, onPrimaryContainer = colors.onPrimarySoft,
        secondary = colors.secondary, onSecondary = colors.onSecondary,
        secondaryContainer = colors.secondaryContainer, onSecondaryContainer = colors.onSecondaryContainer,
        tertiary = colors.coverDefault, onTertiary = colors.onCoverDefault,
        tertiaryContainer = colors.primarySoft, onTertiaryContainer = colors.onPrimarySoft,
        background = colors.bg, onBackground = colors.text,
        surface = colors.surface, onSurface = colors.text,
        surfaceVariant = colors.surfaceHover, onSurfaceVariant = colors.textSecondary,
        surfaceContainerLowest = colors.bg, surfaceContainerLow = colors.surface,
        surfaceContainer = colors.surface, surfaceContainerHigh = colors.surfaceHover,
        surfaceContainerHighest = colors.surfacePressed,
        surfaceDim = colors.bg, surfaceBright = colors.surface,
        outline = colors.border, outlineVariant = colors.divider,
        error = colors.danger, onError = colors.onDanger,
        errorContainer = colors.dangerSoft, onErrorContainer = colors.onDangerSoft,
        inverseSurface = inverse.surface, inverseOnSurface = inverse.text,
        inversePrimary = inverse.primary, surfaceTint = Color.Transparent,
        scrim = Color.Black,
    )
}

private val LightColors = materialColors(LightSemanticColors, dark = false)
private val DarkColors = materialColors(DarkSemanticColors, dark = true)
private val LocalDynamicColor = staticCompositionLocalOf { false }
private val LocalAppTheme = staticCompositionLocalOf { AppTheme.GREEN }
private const val HOVER_BLEND = 0.08f
private const val PRESSED_BLEND = 0.16f
private const val SECONDARY_HOVER_BLEND = 0.06f
private const val SECONDARY_PRESSED_BLEND = 0.12f
private const val MIN_TEXT_CONTRAST = 4.5f
private const val CONTRAST_OFFSET = 0.05f
private const val MIN_STATE_BLEND = 0.001f

private fun accessibleStateColor(base: Color, target: Color, text: Color, blend: Float): Color {
    var amount = blend
    while (amount >= MIN_STATE_BLEND) {
        val candidate = lerp(base, target, amount)
        val light = maxOf(candidate.luminance(), text.luminance())
        val dark = minOf(candidate.luminance(), text.luminance())
        if ((light + CONTRAST_OFFSET) / (dark + CONTRAST_OFFSET) >= MIN_TEXT_CONTRAST) return candidate
        amount /= 2
    }
    return base
}

/** Keep app-specific roles and Material roles derived from the same system palette. */
internal fun dynamicSemanticColors(scheme: ColorScheme, dark: Boolean): ShenSemanticColors {
    val base = if (dark) DarkSemanticColors else LightSemanticColors
    return base.copy(
        bg = scheme.background,
        surface = scheme.surface,
        surfaceHover = scheme.surfaceContainerHigh,
        surfacePressed = scheme.surfaceContainerHighest,
        primary = scheme.primary,
        primaryHover = lerp(scheme.primary, scheme.onSurface, HOVER_BLEND),
        primaryPressed = lerp(scheme.primary, scheme.onSurface, PRESSED_BLEND),
        onPrimary = scheme.onPrimary,
        primarySoft = scheme.primaryContainer,
        onPrimarySoft = scheme.onPrimaryContainer,
        secondary = scheme.secondary,
        onSecondary = scheme.onSecondary,
        secondaryContainer = scheme.secondaryContainer,
        onSecondaryContainer = scheme.onSecondaryContainer,
        secondaryHover = accessibleStateColor(
            scheme.secondaryContainer,
            scheme.onSecondaryContainer,
            scheme.onSecondaryContainer,
            SECONDARY_HOVER_BLEND,
        ),
        secondaryPressed = accessibleStateColor(
            scheme.secondaryContainer,
            scheme.onSecondaryContainer,
            scheme.onSecondaryContainer,
            SECONDARY_PRESSED_BLEND,
        ),
        text = scheme.onSurface,
        textSecondary = scheme.onSurfaceVariant,
        textPlaceholder = scheme.onSurfaceVariant,
        link = scheme.primary,
        divider = scheme.outlineVariant,
        border = scheme.outline,
        borderHover = scheme.onSurfaceVariant,
        borderActive = scheme.primary,
        focusRing = scheme.primary,
        disabledBg = scheme.surfaceContainerHighest,
        disabledText = scheme.onSurfaceVariant,
        disabledBorder = scheme.outlineVariant,
        danger = scheme.error,
        dangerHover = lerp(scheme.error, scheme.onSurface, HOVER_BLEND),
        dangerPressed = lerp(scheme.error, scheme.onSurface, PRESSED_BLEND),
        onDanger = scheme.onError,
        dangerSoft = scheme.errorContainer,
        onDangerSoft = scheme.onErrorContainer,
    )
}

fun resolveShenColors(context: Context, darkTheme: Boolean, dynamicColor: Boolean): ShenSemanticColors = when {
    dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
        val scheme = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dynamicSemanticColors(scheme, darkTheme)
    }

    darkTheme -> DarkSemanticColors

    else -> LightSemanticColors
}

fun resolveShenColors(context: Context, darkTheme: Boolean, theme: AppTheme): ShenSemanticColors = when (theme) {
    AppTheme.SYSTEM -> resolveShenColors(context, darkTheme, true)
    else -> fixedThemeColors(theme, darkTheme)
}

/**
 * 应用主题。
 *
 * minSdk 31 ⇒ 动态取色（Material You）永远可用，无需 Build.VERSION 判断。
 * 这是升级 minSdk 换来的直接收益之一。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun ShenReadTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = LocalDynamicColor.current,
    appTheme: AppTheme? = null,
    content: @Composable () -> Unit,
) {
    val selectedTheme = appTheme ?: if (dynamicColor) AppTheme.SYSTEM else LocalAppTheme.current
    val semantic = resolveShenColors(LocalContext.current, darkTheme, selectedTheme)
    val colorScheme = when {
        semantic === DarkSemanticColors -> DarkColors
        semantic === LightSemanticColors -> LightColors
        else -> materialColors(semantic, darkTheme)
    }
    CompositionLocalProvider(
        LocalShenColors provides semantic,
        LocalDynamicColor provides (selectedTheme == AppTheme.SYSTEM),
        LocalAppTheme provides selectedTheme,
        LocalTonalElevationEnabled provides false,
        LocalRippleConfiguration provides null,
        LocalTextSelectionColors provides TextSelectionColors(semantic.primary, semantic.primarySoft),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ShenReadTypography,
            shapes = Shapes(
                extraSmall = RoundedCornerShape(ShenStyle.CornerControl.dp),
                small = RoundedCornerShape(ShenStyle.CornerControl.dp),
                medium = RoundedCornerShape(ShenStyle.CornerPanel.dp),
                large = RoundedCornerShape(ShenStyle.CornerSheet.dp),
                extraLarge = RoundedCornerShape(ShenStyle.CornerSheet.dp),
            ),
            content = content,
        )
    }
}
