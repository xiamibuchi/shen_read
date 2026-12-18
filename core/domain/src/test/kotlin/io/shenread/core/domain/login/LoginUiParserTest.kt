package io.shenread.core.domain.login

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.login.LoginRow
import org.junit.Test

/**
 * `loginUi` 解析。
 *
 * 解析失败必须返回 null —— 渲染一个空表单让用户猜密码框在哪，
 * 比直接说「该书源未提供登录表单」糟糕得多。
 */
class LoginUiParserTest {

    @Test
    fun `parses v1 array form`() {
        val form = LoginUiParser.parse(
            """[{"name":"账号","type":"text"},{"name":"密码","type":"password"},{"name":"登录","type":"button"}]""",
        )

        assertThat(form).isNotNull()
        assertThat(form!!.rows).hasSize(3)
        assertThat(form.rows[0]).isInstanceOf(LoginRow.Text::class.java)
        assertThat((form.rows[0] as LoginRow.Text).key).isEqualTo("账号")
        assertThat(form.rows[1]).isInstanceOf(LoginRow.Password::class.java)
        assertThat(form.rows[2]).isInstanceOf(LoginRow.Button::class.java)
    }

    @Test
    fun `parses v2 object form with explicit keys`() {
        val form = LoginUiParser.parse(
            """
            {"version":2,"rows":[
              {"type":"text","name":"用户名","key":"username"},
              {"type":"password","name":"密码","key":"password"},
              {"type":"button","name":"立即登录","action":"cookie.setCookie(url,'a=1')"}
            ]}
            """.trimIndent(),
        )

        assertThat(form).isNotNull()
        val rows = form!!.rows
        assertThat((rows[0] as LoginRow.Text).key).isEqualTo("username")
        assertThat((rows[1] as LoginRow.Password).key).isEqualTo("password")
        assertThat((rows[2] as LoginRow.Button).action).contains("setCookie")
        assertThat(form.inputKeys).containsExactly("username", "password").inOrder()
    }

    @Test
    fun `uses defaultValue for source action forms`() {
        val form = LoginUiParser.parse(
            """[{"key":"om_pub","type":"text","name":"发布页","defaultValue":"https://example.test"},{"type":"button","name":"获取线路","action":"source.put('om_line','https://line.test')"}]""",
        )

        assertThat(form).isNotNull()
        assertThat((form!!.rows[0] as LoginRow.Text).value).isEqualTo("https://example.test")
        assertThat((form.rows[1] as LoginRow.Button).action).contains("om_line")
    }

    @Test
    fun `label rows are kept for hints`() {
        val form = LoginUiParser.parse(
            """[{"type":"label","name":"请先关注公众号"},{"type":"text","name":"账号"},{"type":"button","name":"登录"}]""",
        )
        assertThat(form!!.rows.first()).isInstanceOf(LoginRow.Label::class.java)
    }

    @Test
    fun `unknown row types are skipped not fatal`() {
        val form = LoginUiParser.parse(
            """[{"type":"select","name":"线路","key":"line"},
                {"type":"text","name":"账号"},
                {"type":"button","name":"登录"}]""",
        )
        assertThat(form).isNotNull()
        assertThat(form!!.rows).hasSize(3)
        assertThat(form.rows[0]).isInstanceOf(LoginRow.Select::class.java)
    }

    @Test
    fun `form without inputs is rejected`() {
        assertThat(LoginUiParser.parse("""[{"type":"label","name":"请用浏览器登录"}]""")).isNull()
    }

    @Test
    fun `blank and broken input yields null`() {
        assertThat(LoginUiParser.parse(null)).isNull()
        assertThat(LoginUiParser.parse("")).isNull()
        assertThat(LoginUiParser.parse("不是 json")).isNull()
        assertThat(LoginUiParser.parse("""{"rows":"不是数组"}""")).isNull()
    }
}
