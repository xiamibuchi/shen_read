package io.shenread.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.ShenIcon

@Composable
fun SpeechSelectionCard(
    engine: String,
    voice: String,
    onEngine: () -> Unit,
    onVoice: () -> Unit,
    voiceEnabled: Boolean = true,
    footer: @Composable (() -> Unit)? = null,
) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
        Column {
            SpeechSelectionRow("语音引擎", engine, "read-aloud-engine", true, onEngine)
            HorizontalDivider()
            SpeechSelectionRow("音色", voice, "read-aloud-voice", voiceEnabled, onVoice)
            if (footer != null) {
                HorizontalDivider()
                footer()
            }
        }
    }
}

@Composable
private fun SpeechSelectionRow(label: String, value: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(tag)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(
            value,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ShenIcon(ShenIcon.BACK, null, Modifier.size(16.dp).rotate(CHEVRON_ROTATION_DEGREES))
    }
}

private const val CHEVRON_ROTATION_DEGREES = 180f
