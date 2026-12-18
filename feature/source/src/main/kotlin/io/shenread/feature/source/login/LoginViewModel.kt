package io.shenread.feature.source.login

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.source.CookieStore
import io.shenread.core.data.source.LoginService
import io.shenread.core.data.source.SourceLoginActionExecutor
import io.shenread.core.domain.login.LoginUiParser
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.login.LoginForm
import io.shenread.core.model.source.login.LoginRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** 登录方式。 */
enum class LoginMode { WebView, Form }

data class LoginUiState(
    val sourceName: String = "",
    /** Cookie 归属标识（就是书源 URL），同时也是 CookieStore 的 key。 */
    val cookieTag: String = "",
    val loginUrl: String? = null,
    val mode: LoginMode = LoginMode.WebView,
    /** 有值表示该书源声明了原生表单，可以切到表单模式。 */
    val form: LoginForm? = null,
    /** 表单当前填写值（key → value）。 */
    val values: Map<String, String> = emptyMap(),
    val message: String? = null,
    val isLoading: Boolean = false,
) {
    val canSwitchToForm: Boolean get() = form != null && !form.isEmpty

    /** 所有必填项都填了吗。 */
    val formReady: Boolean
        get() = form != null && form.inputKeys.all { values[it]?.isNotBlank() == true }
}

/**
 * 书源登录。
 *
 * 两种方式的取舍：
 * - **WebView**：能处理验证码/短信/扫码，覆盖面最广，作为默认
 * - **原生表单**：`loginUi` 声明了字段的源才可用，填写体验更好
 *
 * 登录成功的判定标准只有一个：**Cookie 真的落进了 CookieStore**。
 * 不去猜「页面里有没有『登录成功』四个字」，那种判断在各站点间毫无通用性。
 */
@HiltViewModel
class LoginViewModel @Inject constructor(
    private val bookSourceRepository: BookSourceRepository,
    private val loginService: LoginService,
    private val loginActionExecutor: SourceLoginActionExecutor,
    savedStateHandle: SavedStateHandle,
    val webPages: io.shenread.core.data.source.SourceWebPages,
    private val contents: io.shenread.core.contracts.repository.ContentSubscriptions,
) : ViewModel() {

    private val sourceUrl: String = savedStateHandle.get<String>(ARG_SOURCE_URL).orEmpty()

    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private var source: BookSource? = null

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val loaded = runCatching { bookSourceRepository.getSource(sourceUrl) }.getOrNull()
                ?: contents.observeSources().first().find { it.sourceUrl == sourceUrl }?.let {
                    val node = com.google.gson.JsonParser.parseString(it.rawJson).asJsonObject
                    fun text(key: String) = node.get(key)?.takeIf { value -> value.isJsonPrimitive }?.asString
                    BookSource(
                        it.sourceUrl,
                        it.sourceName,
                        loginUrl = text("loginUrl") ?: it.sourceUrl,
                        loginUi = text("loginUi"),
                        header = text("header"),
                        jsLib = text("jsLib"),
                        rawJson = it.rawJson,
                    )
                }
            source = loaded
            val saved = loaded?.let {
                runCatching { loginActionExecutor.loginInfo(it) }.getOrDefault(emptyMap())
            }.orEmpty()
            val resolved = loaded?.let { resolveForm(it, saved) }
            val form = resolved?.first
            val values = resolved?.second.orEmpty()
            _uiState.value = LoginUiState(
                sourceName = loaded?.name.orEmpty(),
                cookieTag = sourceUrl,
                loginUrl = loaded?.loginUrl,
                // 有原生表单时默认用表单，没有则退回 WebView
                mode = if (form != null) LoginMode.Form else LoginMode.WebView,
                form = form,
                values = values,
            )
        }
    }

    // The branch order preserves the distinct supported source login formats and fallback.
    @Suppress("CyclomaticComplexMethod")
    private suspend fun resolveForm(
        currentSource: BookSource,
        saved: Map<String, String>,
    ): Pair<LoginForm?, Map<String, String>> {
        val raw = loginActionExecutor.loginUi(currentSource, saved) ?: currentSource.loginUi
        val parsed = LoginUiParser.parse(raw) ?: return null to saved
        val defaults = parsed.rows.mapNotNull { row ->
            when (row) {
                is LoginRow.Text -> row.value?.let { row.key to it }
                is LoginRow.Password -> row.value?.let { row.key to it }
                is LoginRow.Select -> row.value?.let { row.key to it }
                is LoginRow.Toggle -> row.value?.let { row.key to it }
                else -> null
            }
        }.toMap()
        val savedByKey = parsed.rows.mapNotNull { row ->
            val key = when (row) {
                is LoginRow.Text -> row.key to row.name
                is LoginRow.Password -> row.key to row.name
                is LoginRow.Select -> row.key to row.name
                is LoginRow.Toggle -> row.key to row.name
                else -> null
            }
            key?.let { (fieldKey, fieldName) -> saved[fieldName]?.let { fieldKey to it } }
        }.toMap()
        val values = defaults + saved + savedByKey
        val displayed = LoginForm(
            parsed.rows.map { row ->
                val viewName = when (row) {
                    is LoginRow.Text -> row.viewName
                    is LoginRow.Password -> row.viewName
                    is LoginRow.Select -> row.viewName
                    is LoginRow.Toggle -> row.viewName
                    is LoginRow.Label -> row.viewName
                    is LoginRow.Button -> row.viewName
                }
                val display = when {
                    viewName.isNullOrBlank() -> null

                    else -> runCatching {
                        loginActionExecutor.evaluate(currentSource, viewName.orEmpty(), values)
                    }.getOrNull()?.takeIf(String::isNotBlank)
                }
                when (row) {
                    is LoginRow.Text -> row.copy(name = display ?: row.name)
                    is LoginRow.Password -> row.copy(name = display ?: row.name)
                    is LoginRow.Select -> row.copy(name = display ?: row.name)
                    is LoginRow.Toggle -> row.copy(name = display ?: row.name)
                    is LoginRow.Label -> row.copy(name = display ?: row.name)
                    is LoginRow.Button -> row.copy(name = display ?: row.name)
                }
            },
        )
        return displayed to values
    }

    fun switchMode(mode: LoginMode) {
        _uiState.value = _uiState.value.copy(mode = mode, message = null)
    }

    fun onValueChanged(key: String, value: String) {
        onValueChanged(key, value, null)
    }

    fun onValueChanged(key: String, value: String, action: String?) {
        val updated = _uiState.value.values + (key to value)
        _uiState.value = _uiState.value.copy(values = updated)
        val currentSource = source ?: return
        viewModelScope.launch {
            runCatching { loginActionExecutor.saveLoginInfo(currentSource, updated) }
            if (!action.isNullOrBlank()) runActionInternal(currentSource, action, updated)
        }
    }

    /** Runs a non-submit loginUi button, such as a source's route or status action. */
    fun runAction(action: String) {
        val currentSource = source ?: return
        if (action.isBlank()) return
        runActionInternal(currentSource, action, _uiState.value.values)
    }

    private fun runActionInternal(currentSource: BookSource, action: String, values: Map<String, String>) {
        _uiState.value = _uiState.value.copy(isLoading = true, message = null)
        viewModelScope.launch {
            runCatching {
                loginActionExecutor.execute(currentSource, action, values)
            }.onSuccess { result ->
                val updated = values + result.loginData
                runCatching { loginActionExecutor.saveLoginInfo(currentSource, updated) }
                val resolved = resolveForm(currentSource, updated)
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    form = resolved.first,
                    values = resolved.second,
                    message = result.value.takeIf(String::isNotBlank) ?: "书源操作已执行",
                )
            }.onFailure { error ->
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    message = "书源操作失败：${error.message ?: error::class.simpleName}",
                )
            }
        }
    }

    /** WebView 每次页面加载完成后回调。 */
    fun onWebViewCookies(count: Int) {
        if (count <= 0) return
        _uiState.value = _uiState.value.copy(message = "已保存 $count 条 Cookie，可以返回验证登录态")
    }

    /**
     * 原生表单提交。
     *
     * 书源的约定是：把表单字段拼到 `loginUrl` 的查询参数上发一次请求，
     * 服务端 Set-Cookie 之后就算登录成功。这里不解析响应体 ——
     * 各站返回格式千差万别，只看 Cookie 有没有变化。
     */
    fun submitForm() {
        val state = _uiState.value
        val form = state.form ?: return
        if (!state.formReady) {
            _uiState.value = state.copy(message = "请填写完整")
            return
        }
        val base = state.loginUrl?.takeIf { it.isNotBlank() } ?: return

        val currentSource = source
        if (currentSource != null && isScriptLoginUrl(base)) {
            runActionInternal(
                currentSource,
                "if(typeof login === 'function'){login.apply(this);}else{throw new Error('Function login not implements!!!');}",
                state.values,
            )
            return
        }
        _uiState.value = state.copy(isLoading = true, message = null)
        viewModelScope.launch {
            val params = form.inputKeys.associateWith { key -> state.values[key].orEmpty() }
            currentSource?.let { runCatching { loginActionExecutor.saveLoginInfo(it, state.values) } }
            val result = loginService.submitForSource(sourceUrl, base, params)
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                message = if (result.success) {
                    "登录请求已发送（HTTP ${result.statusCode}），可以返回验证"
                } else {
                    "登录请求失败：" + (result.error ?: "HTTP ${result.statusCode}")
                },
            )
        }
    }

    private fun isScriptLoginUrl(value: String): Boolean =
        value.startsWith("@js:", true) || value.startsWith("<js>", true) ||
            (!value.startsWith("http://", true) && !value.startsWith("https://", true))

    /** 清掉该书源的所有 Cookie，用于「退出登录」。 */
    fun clearCookies() {
        viewModelScope.launch {
            CookieStore.clear(sourceUrl)
            _uiState.value = _uiState.value.copy(message = "已清除该书源的 Cookie")
        }
    }

    companion object {
        const val ARG_SOURCE_URL = "sourceUrl"
    }
}
