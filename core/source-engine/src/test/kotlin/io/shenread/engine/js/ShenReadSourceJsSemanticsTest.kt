package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import com.script.ScriptBindings
import com.script.rhino.RhinoScriptEngine
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

/**
 * 书源 JS 语义回归测试。
 *
 * ## 为什么这组测试必须存在
 *
 * `legacy:rhino` 依赖的不是标准 Rhino，也不是官方 htmlunit-core-js，
 * 而是社区 fork `htmlunit-core-js:5.3.0-legado.4`。fork 里加了两个
 * **上游没有的** feature flag（已用 javap 核实，官方 5.7.0 只剩 `FEATURE_E4X`）：
 *
 * - `FEATURE_LEGADO_DYNAMIC_DEFAULT_THIS`
 * - `FEATURE_LEGADO_DYNAMIC_EVAL_REALM`
 *
 * 它们改变了 JS 的作用域语义，使 book source 里两种常见写法成立：
 *
 * 1. 共享库（jsLib）里的辅助函数通过 `this.java` / `this.cache` 访问运行时绑定
 * 2. 经 `eval` / `Function` 构造器执行的代码能看见 `java`、`cookie` 等绑定
 *
 * 如果把引擎换成官方 htmlunit 5.7.0、Mozilla Rhino 1.9.2 或 QuickJS，
 * 这两个语义会**静默丢失** —— 书源不报错，只是解析结果变成空。
 * 因此这组测试是「引擎不可替换」这一结论的可执行证据：
 * 任何人试图升级/替换引擎，这里会先红。
 */
class ShenReadSourceJsSemanticsTest {

    /** 模拟 `java` 绑定：书源脚本调用 `java.xxx()` 的落点。 */
    class FakeJavaBinding(private val token: String = "java") {
        fun marker(): String = "from-$token"
        fun echo(value: String): String = "echo:$value"
    }

    private fun newScope(): Pair<ScriptBindings, ScriptBindings> {
        val parent = ScriptBindings()
        // jsLib 等价物：挂在父作用域上的共享库
        evalOn(
            """
            // 共享库函数：不接收参数，靠裸调用时的 this 拿运行时绑定
            function libMarker() { return this.java.marker() }
            function libEcho(v) { return this.java.echo(v) }
            """.trimIndent(),
            parent,
        )
        // 子作用域把 java 绑定放在自己身上，再把原型链接到 parent（jsLib 所在处）
        val child = ScriptBindings().apply {
            chainTo(parent)
            this["java"] = FakeJavaBinding()
        }
        return parent to child
    }

    private fun evalOn(script: String, scope: ScriptBindings): Any? =
        RhinoScriptEngine.compile(script).eval(scope, EmptyCoroutineContext)

    @Test
    fun `java binding is visible from script`() {
        val (_, scope) = newScope()
        val result = evalOn("java.marker()", scope)
        assertThat(result).isEqualTo("from-java")
    }

    @Test
    fun `java binding converts arguments both ways`() {
        val (_, scope) = newScope()
        assertThat(evalOn("""java.echo("x")""", scope)).isEqualTo("echo:x")
    }

    /**
     * `FEATURE_LEGADO_DYNAMIC_EVAL_REALM`：
     * `eval` 出来的代码必须看得见当前作用域的 `java` 绑定。
     *
     * 标准 ES 里裸 `eval` 就在当前作用域执行，看得见；但**间接 eval**
     * （`(0, eval)` / 别名调用）按规范应在全局作用域执行 —— 那样就看不到
     * 通过 `chainTo` 注入的绑定。fork 把它改成了「当次顶层调用作用域」。
     */
    @Test
    fun `indirect eval sees runtime bindings`() {
        val (_, scope) = newScope()
        val result = evalOn(
            """
            var indirectEval = eval;
            indirectEval('java.marker()');
            """.trimIndent(),
            scope,
        )
        assertThat(result).isEqualTo("from-java")
    }

    /**
     * `FEATURE_LEGADO_DYNAMIC_EVAL_REALM`：
     * `Function` 构造器体内同样看得见绑定。
     */
    @Test
    fun `function constructor sees runtime bindings`() {
        val (_, scope) = newScope()
        val result = evalOn("""Function('return java.marker()')()""", scope)
        assertThat(result).isEqualTo("from-java")
    }

    /**
     * 书源把共享库挂到子作用域后，库函数里的 `this` 仍要能拿到当前作用域的
     * `java`（`FEATURE_LEGADO_DYNAMIC_DEFAULT_THIS`）。
     */
    @Test
    fun `shared library bare call reaches bindings through this`() {
        // newScope 已把 child 的原型链指向 parent，共享库函数就在这里被共享。
        // 注意必须是**裸调用**：`this` 才会取到当次调用作用域的 globalThis。
        // 写成 `obj.libMarker()` 时 `this` 是 obj，拿不到 java —— 这是历史语义，
        // 书源里的 jsLib 也都是按裸调用写法使用的。
        val (_, scope) = newScope()
        val result = evalOn("libMarker()", scope)
        assertThat(result).isEqualTo("from-java")
    }

    /** 编译结果可复用：同一脚本重复 eval 必须得到一致结果。 */
    @Test
    fun `compiled script is reusable`() {
        val (_, scope) = newScope()
        val compiled = RhinoScriptEngine.compile("java.echo('a')")
        val first = compiled.eval(scope, EmptyCoroutineContext)
        val second = compiled.eval(scope, EmptyCoroutineContext)
        assertThat(first).isEqualTo("echo:a")
        assertThat(second).isEqualTo("echo:a")
    }
}
