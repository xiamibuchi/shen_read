package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SourceLoginActionExecutorTest {
    @Test
    fun `dynamic login ui keeps javascript arrays as json`() = runTest {
        val source = BookSource(
            url = "https://source.test",
            name = "测试源",
            loginUrl = "function makeUi(){ return [{type:'text',name:'线路'}]; }",
            loginUi = "@js:makeUi()",
        )
        val executor = SourceLoginActionExecutor(HostServices.Empty, null)

        val ui = executor.loginUi(source, emptyMap())

        assertThat(ui).contains(""""type":"text"""")
    }

    @Test
    fun `action uses source runtime and inline library`() = runTest {
        val source = BookSource(
            url = "https://source.test",
            name = "测试源",
            jsLib = "function choose(){ return 'https://line.test'; }",
        )
        val executor = SourceLoginActionExecutor(HostServices.Empty, null)

        val result = executor.execute(
            source,
            "source.put('om_line', choose()); source.get('om_line')",
            emptyMap(),
        )

        assertThat(result.value).isEqualTo("https://line.test")
    }
}
