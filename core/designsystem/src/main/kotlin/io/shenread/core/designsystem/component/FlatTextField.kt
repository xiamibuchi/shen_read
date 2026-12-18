package io.shenread.core.designsystem.component

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import io.shenread.core.designsystem.theme.ShenTheme
import androidx.compose.material3.OutlinedTextField as MaterialOutlinedTextField

/** Outlined input shared by forms, numeric entry, passwords and select anchors. */
@Composable
fun OutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = MaterialTheme.shapes.small,
) {
    MaterialOutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        prefix = prefix,
        suffix = suffix,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        interactionSource = interactionSource,
        shape = shape,
        colors = flatTextFieldColors(readOnly),
    )
}

@Composable
private fun flatTextFieldColors(readOnly: Boolean): TextFieldColors {
    val c = ShenTheme.colors
    val background = if (readOnly) c.surfaceHover else c.surface
    return OutlinedTextFieldDefaults.colors(
        focusedTextColor = c.text,
        unfocusedTextColor = c.text,
        disabledTextColor = c.disabledText,
        focusedContainerColor = background,
        unfocusedContainerColor = background,
        disabledContainerColor = c.disabledBg,
        errorContainerColor = c.dangerSoft,
        cursorColor = c.primary,
        errorCursorColor = c.danger,
        focusedBorderColor = c.borderActive,
        unfocusedBorderColor = c.border,
        disabledBorderColor = c.disabledBorder,
        errorBorderColor = c.danger,
        focusedLabelColor = c.primary,
        unfocusedLabelColor = c.textSecondary,
        disabledLabelColor = c.disabledText,
        errorLabelColor = c.danger,
        focusedPlaceholderColor = c.textPlaceholder,
        unfocusedPlaceholderColor = c.textPlaceholder,
        disabledPlaceholderColor = c.disabledText,
        errorSupportingTextColor = c.danger,
    )
}
