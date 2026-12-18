package io.shenread.core.ui.component

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.Card
import io.shenread.core.designsystem.component.ShenIcon
import io.shenread.core.designsystem.component.ShenIconButton
import io.shenread.core.designsystem.theme.ShenStyle

@Composable
internal fun ReaderImageFloatingPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier.padding(horizontal = 12.dp, vertical = 8.dp).widthIn(max = 420.dp).fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = .94f),
        content = content,
    )
}

@Composable
internal fun ReaderImageTool(
    icon: ShenIcon,
    label: String,
    action: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean? = null,
) {
    ShenIconButton(
        modifier = modifier.size(ShenStyle.TouchTarget.dp).semantics {
            contentDescription = label
            if (active != null) stateDescription = if (active) "开启" else "关闭"
        },
        onClick = action,
        enabled = enabled,
    ) {
        if (active == true && enabled) {
            ShenIcon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        } else {
            ShenIcon(icon, null, Modifier.size(20.dp))
        }
    }
}
