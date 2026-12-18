package io.shenread.feature.source.login

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.Button
import io.shenread.core.designsystem.component.DropdownMenu
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.ShenDropdownMenuItem
import io.shenread.core.designsystem.component.ShenPageTopBar
import io.shenread.core.designsystem.component.ShenTabs
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.source.login.LoginRow

/**
 * 书源登录页。
 *
 * 两种模式共用一页：WebView（默认，覆盖面广）与原生表单（书源声明了 loginUi 时）。
 * 切换 Tab 而不是分成两个入口 —— 用户不关心实现差异，只想「登进去」。
 */
@Composable
fun LoginScreen(onBack: () -> Unit, modifier: Modifier = Modifier, viewModel: LoginViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        modifier = modifier,
        topBar = {
            ShenPageTopBar(
                title = state.sourceName.ifBlank { "登录" },
                onBack = onBack,
                actions = {
                    TextButton(onClick = viewModel::clearCookies) { Text("清除登录") }
                },
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (state.canSwitchToForm) {
                ShenTabs(
                    titles = listOf("表单登录", "网页登录"),
                    selectedIndex = if (state.mode == LoginMode.Form) 0 else 1,
                    onTabSelected = { viewModel.switchMode(if (it == 0) LoginMode.Form else LoginMode.WebView) },
                )
            }

            state.message?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            val loginUrl = state.loginUrl
            when {
                state.mode == LoginMode.WebView && loginUrl.isNullOrBlank() -> Text(
                    text = "该书源没有声明登录地址（loginUrl）",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )

                state.mode == LoginMode.WebView -> WebViewLogin(
                    webPages = viewModel.webPages,
                    url = loginUrl.orEmpty(),
                    cookieTag = state.cookieTag,
                    onCookiesSaved = viewModel::onWebViewCookies,
                    modifier = Modifier.fillMaxSize(),
                )

                else -> LoginFormContent(
                    rows = state.form?.rows.orEmpty(),
                    values = state.values,
                    ready = state.formReady,
                    isLoading = state.isLoading,
                    onValueChanged = { key, value, action -> viewModel.onValueChanged(key, value, action) },
                    onSubmit = viewModel::submitForm,
                    onAction = viewModel::runAction,
                )
            }
        }
    }
}

@Composable
private fun LoginFormContent(
    rows: List<LoginRow>,
    values: Map<String, String>,
    ready: Boolean,
    isLoading: Boolean,
    onValueChanged: (String, String, String?) -> Unit,
    onSubmit: () -> Unit,
    onAction: (String) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        rows.forEach { row ->
            when (row) {
                is LoginRow.Label -> Text(
                    text = row.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                is LoginRow.Text -> FilledTextField(
                    value = values[row.key].orEmpty(),
                    onValueChange = { onValueChanged(row.key, it, null) },
                    hint = row.name,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                is LoginRow.Password -> FilledTextField(
                    value = values[row.key].orEmpty(),
                    onValueChange = { onValueChanged(row.key, it, null) },
                    hint = row.name,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )

                is LoginRow.Select -> {
                    var expanded by remember(row.key) { mutableStateOf(false) }
                    Box(modifier = Modifier.fillMaxWidth()) {
                        TextButton(
                            onClick = { expanded = true },
                            enabled = !isLoading,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("${row.name}：${values[row.key].orEmpty()}") }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            row.options.forEach { option ->
                                ShenDropdownMenuItem(
                                    text = { Text(option) },
                                    onClick = {
                                        expanded = false
                                        onValueChanged(row.key, option, row.action)
                                    },
                                )
                            }
                        }
                    }
                }

                is LoginRow.Toggle -> {
                    val options = row.options
                    val current = values[row.key].orEmpty()
                    val next = if (options.isEmpty()) {
                        current
                    } else {
                        val index = options.indexOf(current).takeIf { it >= 0 } ?: -1
                        options[(index + 1) % options.size]
                    }
                    Button(
                        onClick = { onValueChanged(row.key, next, row.action) },
                        enabled = !isLoading && options.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("${row.name}：$current") }
                }

                is LoginRow.Button -> Row(modifier = Modifier.fillMaxWidth()) {
                    val action = row.action?.takeIf(String::isNotBlank)
                    Button(
                        onClick = { action?.let(onAction) ?: onSubmit() },
                        enabled = !isLoading && (action != null || ready),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(row.name)
                    }
                }
            }
        }
    }
}
