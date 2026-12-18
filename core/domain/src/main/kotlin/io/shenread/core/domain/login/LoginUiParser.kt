package io.shenread.core.domain.login

import com.google.gson.JsonParser
import io.shenread.core.model.source.login.LoginForm
import io.shenread.core.model.source.login.LoginRow

/**
 * 解析书源的 `loginUi` 字段。
 *
 * 现实中存在两种格式，都要认：
 *
 * **v1（数组）** —— 老书源常见：
 * ```json
 * [{"name":"账号","type":"text"},{"name":"密码","type":"password"},{"name":"登录","type":"button"}]
 * ```
 * `key` 缺省时用 `name`（提交时把它当参数名）。
 *
 * **v2（对象）** —— 新版，带版本号与 rows：
 * ```json
 * {"version":2,"rows":[{"type":"text","name":"账号","key":"username"}]}
 * ```
 *
 * 解析失败一律返回 null —— 登录页宁可显示「该书源未提供登录表单」，
 * 也不要渲染出一堆空白输入框让用户猜。
 */
object LoginUiParser {

    fun parse(loginUi: String?): LoginForm? {
        val text = loginUi?.trim().orEmpty()
        if (text.isEmpty()) return null

        val element = runCatching { JsonParser.parseString(text) }.getOrNull() ?: return null

        val rows = when {
            element.isJsonArray -> element.asJsonArray.mapNotNull { rowOf(it) }

            element.isJsonObject -> {
                val obj = element.asJsonObject
                val array = obj.get("rows")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
                array.mapNotNull { rowOf(it) }
            }

            else -> return null
        }
        if (rows.isEmpty()) return null
        // 纯说明页没有可操作内容，不应覆盖网页登录入口。
        if (rows.none {
                it is LoginRow.Text || it is LoginRow.Password ||
                    it is LoginRow.Select || it is LoginRow.Toggle || it is LoginRow.Button
            }
        ) {
            return null
        }
        return LoginForm(rows)
    }

    private fun rowOf(element: com.google.gson.JsonElement): LoginRow? {
        val obj = runCatching { element.asJsonObject }.getOrNull() ?: return null
        val type = obj.str("type")?.lowercase().orEmpty()
        val name = obj.str("name").orEmpty()
        val key = obj.str("key").orEmpty().ifBlank { name }
        val viewName = obj.str("viewName")
        val value = obj.str("value") ?: obj.str("default") ?: obj.str("defaultValue")
        if (name.isBlank()) return null

        return when (type) {
            "text", "email", "number", "" -> LoginRow.Text(key, name, value, viewName)

            "password" -> LoginRow.Password(key, name, value, viewName)

            "label", "info" -> LoginRow.Label(name, viewName)

            "select" -> LoginRow.Select(
                key,
                name,
                obj.strings("chars", "options", "values"),
                value,
                obj.str("action"),
                viewName,
            )

            "toggle" -> LoginRow.Toggle(
                key,
                name,
                obj.strings("chars", "options", "values"),
                value,
                obj.str("action"),
                viewName,
            )

            "button", "submit" -> LoginRow.Button(name, obj.str("action"), viewName)

            else -> null
        }
    }

    private fun com.google.gson.JsonObject.str(key: String): String? = get(key)?.takeIf {
        it.isJsonPrimitive
    }?.asString?.takeIf { it.isNotBlank() }

    private fun com.google.gson.JsonObject.strings(vararg keys: String): List<String> = keys.asSequence()
        .mapNotNull { key ->
            get(key)?.let { value ->
                when {
                    value.isJsonArray -> value.asJsonArray.mapNotNull {
                        it.takeIf { item -> item.isJsonPrimitive }?.asString
                    }

                    value.isJsonPrimitive -> listOf(value.asString)

                    else -> emptyList()
                }
            }
        }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
}
