package io.shenread.core.ui.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDialog
import io.shenread.core.designsystem.component.TextButton
import kotlinx.coroutines.launch

@Composable
fun PrivacyUnlockDialog(
    biometricAvailable: Boolean,
    biometricEnabled: Boolean,
    error: String? = null,
    onPassword: suspend (String) -> Boolean,
    onBiometric: () -> Unit,
    onDismiss: () -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    ShenDialog(
        onDismissRequest = { if (!checking) onDismiss() },
        title = { Text("解锁私密内容") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                FilledTextField(
                    password,
                    { password = it },
                    hint = "私密密码",
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = !checking,
                    visualTransformation = PasswordVisualTransformation(),
                )
                (error ?: if (failed) "密码错误" else null)?.let { Text(it, Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    checking = true
                    scope.launch {
                        if (onPassword(password)) onDismiss() else failed = true
                        checking = false
                    }
                },
                enabled = password.isNotBlank() && !checking,
            ) { Text("解锁") }
        },
        dismissButton = if (biometricAvailable && biometricEnabled) {
            {
                TextButton(onClick = onBiometric, enabled = !checking) { Text("使用生物识别") }
            }
        } else {
            null
        },
    )
}
