package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.SourceEngine
import org.junit.Test

/**
 * 确认 E4X 已按语料结论移除。
 *
 * 3,528 个真实书源中零使用，因此删掉了 `xmlimpl`（5,922 行）。
 * 这个测试锁住「移除后的行为」：`XML` 不再是全局对象。
 *
 * 如果将来某个书源真的需要 E4X，这个测试会提醒开发者：
 * 需要重新引入实现，而不是让脚本静默失效。
 */
class E4xRemovedTest {

    private val engine = SourceEngine(JsRuntime(HostServices.Empty))

    @Test
    fun `XML global is no longer defined`() {
        assertThat(engine.evaluateJs("typeof XML", null)).isEqualTo("undefined")
        assertThat(engine.evaluateJs("typeof XMLList", null)).isEqualTo("undefined")
    }

    @Test
    fun `touching XML throws inside the script but not to the caller`() {
        // 脚本里会得到 ReferenceError，引擎侧降级为 null —— 与其它 JS 错误一致
        assertThat(engine.evaluateJs("new XML('<a>1</a>')", null)).isNull()
    }

    @Test
    fun `rest of the JS surface is unaffected`() {
        // 移除 E4X 不能波及正常能力
        assertThat(engine.evaluateJs("java.hexEncodeToString('ab')", null)).isEqualTo("6162")
        assertThat(engine.evaluateJs("JSON.stringify({a:1})", null)).isEqualTo("""{"a":1}""")
        assertThat(engine.evaluateJs("[1,2].length", null)).isEqualTo(2)
    }
}
