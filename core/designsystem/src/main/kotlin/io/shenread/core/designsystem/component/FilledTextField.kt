package io.shenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenTheme

/** Compact filled input: inline hint and a stable accessible name, without a floating label. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilledTextField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    supportingText: @Composable (() -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingIcon: @Composable (() -> Unit)? = null,
    errorMessage: String? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    containerColor: Color = ShenTheme.colors.surface,
) {
    val c = ShenTheme.colors
    val source = remember { MutableInteractionSource() }
    val background = when {
        !enabled -> c.disabledBg
        errorMessage != null -> c.dangerSoft
        else -> containerColor
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.defaultMinSize(minWidth = TextFieldDefaults.MinWidth).heightIn(min = 48.dp)
            .semantics {
                contentDescription = hint
                if (errorMessage != null) error(errorMessage)
            },
        enabled = enabled,
        readOnly = readOnly,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        textStyle = textStyle.copy(color = if (enabled) c.text else c.disabledText),
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        interactionSource = source,
        cursorBrush = SolidColor(if (errorMessage != null) c.danger else c.primary),
        decorationBox = { innerTextField ->
            TextFieldDefaults.DecorationBox(
                value = value,
                innerTextField = innerTextField,
                enabled = enabled,
                singleLine = singleLine,
                visualTransformation = visualTransformation,
                interactionSource = source,
                placeholder = { Text(hint) },
                supportingText = supportingText ?: errorMessage?.let { message -> { Text(message) } },
                leadingIcon = leadingIcon,
                trailingIcon = trailingIcon,
                isError = errorMessage != null,
                colors = TextFieldDefaults.colors(
                    focusedPlaceholderColor = c.textPlaceholder,
                    unfocusedPlaceholderColor = c.textPlaceholder,
                    disabledPlaceholderColor = c.disabledText,
                    errorPlaceholderColor = c.textPlaceholder,
                    errorSupportingTextColor = c.danger,
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                container = { Box(Modifier.background(background, MaterialTheme.shapes.small)) },
            )
        },
    )
}
