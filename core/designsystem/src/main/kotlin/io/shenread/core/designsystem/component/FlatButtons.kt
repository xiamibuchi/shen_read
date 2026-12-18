package io.shenread.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenTheme
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.TextButton as MaterialTextButton

/** Native button semantics and touch targets, with shared flat colors. */
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val focus = if (focused) Modifier.border(2.dp, ShenTheme.colors.focusRing, shape) else Modifier
    MaterialButton(
        onClick = onClick,
        modifier = (if (compact) modifier else modifier.heightIn(min = 48.dp)).then(focus),
        enabled = enabled,
        shape = shape,
        colors = flatButtonColors(ButtonStyle.Primary, source),
        elevation = null,
        border = border,
        contentPadding = contentPadding,
        interactionSource = source,
        content = content,
    )
}

@Composable
fun FilledTonalButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val focus = if (focused) Modifier.border(2.dp, ShenTheme.colors.focusRing, shape) else Modifier
    MaterialButton(
        onClick = onClick,
        modifier = (if (compact) modifier else modifier.heightIn(min = 48.dp)).then(focus),
        enabled = enabled,
        shape = shape,
        colors = flatButtonColors(ButtonStyle.Tonal, source),
        elevation = null,
        border = border,
        contentPadding = contentPadding,
        interactionSource = source,
        content = content,
    )
}

@Composable
fun OutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val focus = if (focused) Modifier.border(2.dp, ShenTheme.colors.focusRing, shape) else Modifier
    MaterialButton(
        onClick = onClick,
        modifier = (if (compact) modifier else modifier.heightIn(min = 48.dp)).then(focus),
        enabled = enabled,
        shape = shape,
        colors = flatButtonColors(ButtonStyle.Tonal, source),
        elevation = null,
        border = border,
        contentPadding = contentPadding,
        interactionSource = source,
        content = content,
    )
}

@Composable
fun TextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.small,
    contentColor: Color = Color.Unspecified,
    border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val source = interactionSource ?: remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val focus = if (focused) Modifier.border(2.dp, ShenTheme.colors.focusRing, shape) else Modifier
    MaterialTextButton(
        onClick = onClick,
        modifier = modifier.then(focus),
        enabled = enabled,
        shape = shape,
        colors = if (contentColor == Color.Unspecified) {
            flatButtonColors(ButtonStyle.Text, source)
        } else {
            ButtonDefaults.textButtonColors(contentColor = contentColor)
        },
        border = border,
        contentPadding = contentPadding,
        interactionSource = source,
        content = content,
    )
}

private enum class ButtonStyle { Primary, Tonal, Text }

@Composable
private fun flatButtonColors(style: ButtonStyle, source: MutableInteractionSource): ButtonColors {
    val c = ShenTheme.colors
    val pressed by source.collectIsPressedAsState()
    val hovered by source.collectIsHoveredAsState()
    val primary = when {
        pressed -> c.primaryPressed
        hovered -> c.primaryHover
        else -> c.primary
    }
    val secondary = when {
        pressed -> c.secondaryPressed
        hovered -> c.secondaryHover
        else -> c.secondaryContainer
    }
    val (background, foreground) = when (style) {
        ButtonStyle.Primary -> primary to c.onPrimary
        ButtonStyle.Tonal -> secondary to c.onSecondaryContainer
        ButtonStyle.Text -> Color.Transparent to primary
    }
    return ButtonDefaults.buttonColors(
        containerColor = background,
        contentColor = foreground,
        disabledContainerColor = if (style == ButtonStyle.Text) Color.Transparent else c.disabledBg,
        disabledContentColor = c.disabledText,
    )
}
