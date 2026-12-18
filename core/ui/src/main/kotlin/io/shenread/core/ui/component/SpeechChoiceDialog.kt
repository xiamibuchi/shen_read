package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.designsystem.component.shenClickable

@Composable
fun SpeechChoiceDialog(
    title: String,
    entries: List<Pair<String, String>>,
    selected: String,
    loading: Boolean,
    select: (String) -> Unit,
    dismiss: () -> Unit,
    footer: @Composable (() -> Unit)? = null,
) {
    ShenDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column {
                Column(
                    Modifier.weight(1f, fill = false).heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                ) {
                    entries.distinctBy { it.first }.forEach { (id, label) ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .shenClickable(enabled = !loading, role = Role.RadioButton) {
                                    select(id)
                                    dismiss()
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = id == selected, onClick = null, enabled = !loading)
                            Text(label)
                        }
                    }
                }
                footer?.invoke()
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("read-aloud-drawer-done")) { Text("完成") }
        },
    )
}
