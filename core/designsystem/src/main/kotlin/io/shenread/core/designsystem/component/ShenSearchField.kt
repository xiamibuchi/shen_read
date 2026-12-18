package io.shenread.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.theme.ShenStyle

/** Standard single-line search input; the caller owns the search action. */
@Composable
fun ShenSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Search,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    FilledTextField(
        value = value,
        onValueChange = onValueChange,
        hint = hint,
        modifier = modifier,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = keyboardActions,
        leadingIcon = {
            ShenIcon(ShenIcon.SEARCH, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        },
    )
}

/** Compact search for a toolbar. [inputModifier] applies to the editable field. */
@Composable
fun ShenSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colors = MaterialTheme.colorScheme
    val textStyle = MaterialTheme.typography.bodySmall
    val touchTarget = ShenStyle.TouchTarget.dp
    Row(
        modifier.background(colors.surface, MaterialTheme.shapes.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).heightIn(min = touchTarget).padding(start = 10.dp)
                .then(inputModifier).semantics { contentDescription = hint },
            singleLine = true,
            textStyle = textStyle.copy(color = colors.onSurface),
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = keyboardActions,
            decorationBox = { field ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        Text(hint, style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    field()
                }
            },
        )
        ShenIconButton(onClick = onClose, modifier = Modifier.size(touchTarget)) {
            ShenIcon(ShenIcon.CLOSE, "收起搜索", Modifier.size(18.dp))
        }
    }
}
