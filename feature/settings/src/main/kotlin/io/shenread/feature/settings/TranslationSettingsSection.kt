package io.shenread.feature.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.shenread.core.designsystem.component.FilledTextField
import io.shenread.core.designsystem.component.RadioButton
import io.shenread.core.designsystem.component.ShenLinearProgress
import io.shenread.core.model.translation.TranslationProviderKind
import io.shenread.core.model.translation.TranslationResponseFormat
import io.shenread.core.model.translation.TranslationServiceSettings
import io.shenread.core.model.translation.translationLanguages
import io.shenread.core.ui.component.SettingsFormField
import io.shenread.core.ui.component.SettingsFormRow
import io.shenread.core.ui.component.TranslationLanguagePicker
import java.net.URI

@Composable
internal fun TranslationSettingsSection(model: SettingsViewModel) {
    val settings by model.translationSettings.collectAsStateWithLifecycle()
    val saving by model.translationSaving.collectAsStateWithLifecycle()
    val stored = settings
    if (stored == null) {
        ShenLinearProgress(Modifier.fillMaxWidth())
    } else {
        TranslationServiceForm(
            stored,
            saving,
            model::updateTranslation,
        )
    }
}

@Composable
private fun TranslationServiceForm(
    stored: TranslationServiceSettings,
    saving: Boolean,
    save: (TranslationServiceSettings) -> Unit,
) {
    val service = stored
    var draft by remember(service) { mutableStateOf(service) }
    var attemptedSave by remember(service) { mutableStateOf(false) }
    val normalized = draft.normalized()
    val errors = normalized.validationErrors()
    val displayedErrors = if (attemptedSave) errors else emptyMap()

    SettingsBlock("翻译服务", "翻页不会自动发起翻译；翻译时会将所选文字发送给当前服务。") {
        ProviderPicker(draft.provider, !saving) { draft = draft.copy(provider = it) }
        if (draft.provider == TranslationProviderKind.OPENAI_COMPATIBLE) {
            OpenAiServiceFields(draft, !saving, displayedErrors) { draft = it }
            ResponseFormatPicker(draft.responseFormat, !saving) { draft = draft.copy(responseFormat = it) }
        }
    }
    TranslationLanguageFields(draft) { draft = it }
    SettingsAction(
        label = if (saving) "正在保存…" else "保存翻译设置",
        onClick = {
            attemptedSave = true
            if (errors.isEmpty()) {
                save(normalized)
            }
        },
        enabled = !saving && normalized != service,
        primary = true,
    )
}

@Composable
private fun TranslationLanguageFields(
    draft: TranslationServiceSettings,
    update: (TranslationServiceSettings) -> Unit,
) {
    SettingsBlock("翻译语言") {
        val options = translationLanguages
        val sources = mapOf("auto" to "自动检测") + options
        TranslationLanguagePicker("默认原文", draft.sourceLanguage, sources) {
            update(draft.copy(sourceLanguage = it))
        }
        TranslationLanguagePicker("默认译文", draft.targetLanguage, options) {
            update(draft.copy(targetLanguage = it))
        }
    }
}

@Composable
private fun ProviderPicker(
    selected: TranslationProviderKind,
    enabled: Boolean,
    select: (TranslationProviderKind) -> Unit,
) {
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        ProviderOption(
            "Google 翻译",
            "需要联网，无需 API Key",
            selected == TranslationProviderKind.GOOGLE,
            enabled,
        ) { select(TranslationProviderKind.GOOGLE) }
        ProviderOption(
            "OpenAI 兼容",
            "使用自定义接口、密钥和模型",
            selected == TranslationProviderKind.OPENAI_COMPATIBLE,
            enabled,
        ) { select(TranslationProviderKind.OPENAI_COMPATIBLE) }
    }
}

@Composable
private fun ProviderOption(title: String, summary: String, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    SettingsFormRow(
        title = title,
        summary = summary,
        onClick = select,
        enabled = enabled,
        chevron = false,
        leading = { RadioButton(selected, onClick = null, enabled = enabled) },
    )
}

@Composable
private fun OpenAiServiceFields(
    draft: TranslationServiceSettings,
    enabled: Boolean,
    errors: Map<String, String>,
    change: (TranslationServiceSettings) -> Unit,
) {
    TranslationField("接口地址", draft.baseUrl, enabled, errors["接口地址"], KeyboardType.Uri, "https://api.openai.com/v1") {
        change(draft.copy(baseUrl = it))
    }
    TranslationField("API Key", draft.apiKey, enabled, errors["API Key"], KeyboardType.Password, "sk-…") {
        change(draft.copy(apiKey = it))
    }
    TranslationField("模型名称", draft.model, enabled, errors["模型名称"], hint = "例如 gpt-4o-mini") {
        change(draft.copy(model = it))
    }
}

@Composable
private fun ResponseFormatPicker(
    selected: TranslationResponseFormat,
    enabled: Boolean,
    select: (TranslationResponseFormat) -> Unit,
) {
    Text(
        "模型返回格式",
        Modifier.padding(start = 4.dp, top = 8.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column(Modifier.fillMaxWidth().selectableGroup()) {
        ProviderOption(
            "批量 JSON",
            "一次翻译多段文字，适合能按格式返回的模型。",
            selected == TranslationResponseFormat.JSON_BATCH,
            enabled,
        ) { select(TranslationResponseFormat.JSON_BATCH) }
        ProviderOption(
            "纯文本",
            "每段单独请求，模型只需返回译文。翻译整页时请求更多。",
            selected == TranslationResponseFormat.PLAIN_TEXT,
            enabled,
        ) { select(TranslationResponseFormat.PLAIN_TEXT) }
    }
}

@Composable
private fun TranslationField(
    title: String,
    value: String,
    enabled: Boolean,
    error: String?,
    keyboardType: KeyboardType = KeyboardType.Ascii,
    hint: String? = null,
    change: (String) -> Unit,
) {
    SettingsFormField(
        label = title,
        value = value,
        hint = hint ?: title,
        onValueChange = change,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        visualTransformation = if (keyboardType == KeyboardType.Password) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        errorMessage = error,
    )
}

private fun TranslationServiceSettings.normalized() = copy(
    baseUrl = baseUrl.trim(),
    apiKey = apiKey.trim(),
    model = model.trim(),
    sourceLanguage = sourceLanguage.trim(),
    targetLanguage = targetLanguage.trim(),
)

private fun TranslationServiceSettings.validationErrors() = buildMap {
    if (sourceLanguage.isBlank()) put("原文语言", "请输入原文语言，或填写 auto。")
    if (targetLanguage.isBlank()) put("译文语言", "请输入译文语言，例如 zh-CN。")
    if (provider == TranslationProviderKind.OPENAI_COMPATIBLE) {
        val address = runCatching { URI(baseUrl) }.getOrNull()
        if (address?.scheme?.lowercase() !in setOf("http", "https") || address?.host == null) {
            put("接口地址", "请输入完整接口地址，例如 https://api.openai.com/v1。")
        }
        if (apiKey.isBlank()) put("API Key", "请输入 API Key。")
        if (model.isBlank()) put("模型名称", "请输入服务提供的模型名称。")
    }
}
