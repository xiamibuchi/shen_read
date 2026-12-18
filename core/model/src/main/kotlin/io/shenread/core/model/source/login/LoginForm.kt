package io.shenread.core.model.source.login

/**
 * 书源登录表单（`loginUi` 字段）。
 *
 * 书源作者用它声明「登录需要填什么」，App 负责渲染成原生输入框。
 * 旧实现（Legado 的 `LoginUiV2`）支持 text/password/select/toggle/button/label
 * 六种行与 state/error/login/close 四个回传命令，是一套小型 UI 协议。
 *
 * 当前模型覆盖文本、密码、下拉选择、状态切换、说明文字和按钮，并保留
 * `viewName`、默认值及动作脚本，兼容多线路源的登录面板协议。
 */
data class LoginForm(val rows: List<LoginRow>) {
    /** 需要用户填写的字段（不含说明与按钮），用于判断表单是否填完整。 */
    val inputKeys: List<String>
        get() = rows.mapNotNull {
            when (it) {
                is LoginRow.Text -> it.key
                is LoginRow.Password -> it.key
                is LoginRow.Select -> it.key
                is LoginRow.Toggle -> it.key
                else -> null
            }
        }

    val isEmpty: Boolean get() = rows.isEmpty()
}

sealed interface LoginRow {
    /** 普通输入框。 */
    data class Text(val key: String, val name: String, val value: String? = null, val viewName: String? = null) :
        LoginRow

    /** 密码输入框（界面上做遮挡）。 */
    data class Password(val key: String, val name: String, val value: String? = null, val viewName: String? = null) :
        LoginRow

    /** 下拉选择；[action] 在选项变化后执行。 */
    data class Select(
        val key: String,
        val name: String,
        val options: List<String>,
        val value: String? = null,
        val action: String? = null,
        val viewName: String? = null,
    ) : LoginRow

    /** 多状态切换；[action] 在状态变化后执行。 */
    data class Toggle(
        val key: String,
        val name: String,
        val options: List<String>,
        val value: String? = null,
        val action: String? = null,
        val viewName: String? = null,
    ) : LoginRow

    /** 纯说明文字。 */
    data class Label(val name: String, val viewName: String? = null) : LoginRow

    /** 按钮；[action] 是登录成功后要执行的 JS，空表示「提交表单」。 */
    data class Button(val name: String, val action: String? = null, val viewName: String? = null) : LoginRow
}
