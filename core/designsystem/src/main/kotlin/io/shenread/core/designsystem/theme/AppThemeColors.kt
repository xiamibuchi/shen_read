@file:Suppress("MagicNumber")

package io.shenread.core.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import io.shenread.core.model.settings.AppTheme

internal fun fixedThemeColors(theme: AppTheme, dark: Boolean): ShenSemanticColors {
    val accent = accentFor(theme) ?: return if (dark) DarkSemanticColors else LightSemanticColors
    val lightAccent = lerp(accent, Color.White, .62f)
    val background = if (dark) lerp(Color(0xFF101214), accent, .08f) else lerp(Color.White, accent, .04f)
    val surface = if (dark) lerp(Color(0xFF1B1D20), accent, .10f) else Color.White
    val text = themeColor(dark, Color(0xFF202123), Color(0xFFE5E3E4))
    val secondaryText = themeColor(dark, Color(0xFF555B5F), Color(0xFFBFC1C4))
    val primary = themeColor(dark, accent, lightAccent)
    val onPrimary = themeColor(dark, Color.White, Color(0xFF141A20))
    val container = if (dark) lerp(Color(0xFF1B1D20), accent, .48f) else lerp(Color.White, accent, .17f)
    val onContainer = if (dark) Color(0xFFF0EEF2) else Color(0xFF202123)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = primary, onPrimary = onPrimary,
        primaryContainer = container, onPrimaryContainer = onContainer,
        secondary = primary, onSecondary = onPrimary,
        secondaryContainer = container, onSecondaryContainer = onContainer,
        background = background, onBackground = text,
        surface = surface, onSurface = text, onSurfaceVariant = secondaryText,
        surfaceContainerHigh = lerp(surface, primary, if (dark) .08f else .04f),
        surfaceContainerHighest = lerp(surface, primary, if (dark) .14f else .08f),
        outline = if (dark) Color(0xFF979BA0) else Color(0xFF707579),
        outlineVariant = if (dark) Color(0xFF45494D) else Color(0xFFD3D7D8),
    )
    return dynamicSemanticColors(scheme, dark)
}

private fun themeColor(dark: Boolean, lightColor: Color, darkColor: Color): Color = if (dark) darkColor else lightColor

private fun accentFor(theme: AppTheme): Color? = when (theme) {
    AppTheme.BLUE -> Color(0xFF315F82)
    AppTheme.PURPLE -> Color(0xFF665386)
    AppTheme.ROSE -> Color(0xFF85505F)
    AppTheme.AMBER -> Color(0xFF725A28)
    AppTheme.GRAPHITE -> Color(0xFF505F68)
    else -> null
}
