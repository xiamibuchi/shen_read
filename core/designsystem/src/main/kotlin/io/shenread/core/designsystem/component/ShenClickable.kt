package io.shenread.core.designsystem.component

import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

/** Shared click entry point. It keeps indication and interaction policy inside the design system. */
fun Modifier.shenClickable(
    enabled: Boolean = true,
    role: Role? = null,
    onClickLabel: String? = null,
    onClick: () -> Unit,
): Modifier = clickable(
    enabled = enabled,
    role = role,
    onClickLabel = onClickLabel,
    interactionSource = null,
    indication = null,
    onClick = onClick,
)
