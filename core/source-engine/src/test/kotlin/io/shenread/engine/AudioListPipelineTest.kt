package io.shenread.engine

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.js.JsRuntime
import org.junit.Test

class AudioListPipelineTest {
    @Test fun putValuesAreRulesEvaluatedAgainstTheCurrentItem() {
        val engine = SourceEngine(JsRuntime(strict = true)).setContent("""{"id":12,"title":"节目"}""")
        assertThat(engine.getString("title@put:{book:id}")).isEqualTo("节目")
        assertThat(engine.getString("@get:{book}")).isEqualTo("12")
        assertThat(engine.getString("https://audio.test/?id=@get:{book}")).isEqualTo("https://audio.test/?id=12")
    }

    @Test fun jsWrappedJsonListsKeepObjectsForChildRulesAndJavaMapScripts() {
        val runtime = JsRuntime(strict = true)
        val engine = SourceEngine(runtime).setContent("""{"info":{"Datas":[{"id":12,"name":"三体"}]}}""")
        val nodes = engine.getElementList("<js>JSON.stringify(JSON.parse(result).info.Datas)</js>\n$.[*]")
        assertThat(nodes).hasSize(1)
        val child = engine.fork(nodes.single())
        assertThat(child.getString("name")).isEqualTo("三体")
        assertThat(child.getString("$.name")).isEqualTo("三体")
        assertThat(child.getString("https://site.test/detail?id={{$.id}}")).isEqualTo("https://site.test/detail?id=12")
        assertThat(child.getString("{{$.name}} 节目")).isEqualTo("三体 节目")
        assertThat(child.getString("@js:java.getString('name') + ':' + java.getString('id')"))
            .isEqualTo("三体:12")
        assertThat(child.getString("@js:result='changed'; var n=java.getString('name'); result + ':' + n"))
            .isEqualTo("changed:三体")
        assertThat(child.getString("https://site.test/detail?id={$.id}")).isEqualTo("https://site.test/detail?id=12")
        assertThat(child.getString("/detail?id={{$.id}}")).isEqualTo("/detail?id=12")
        assertThat(child.getString("<js>String(result).match(/id=(\\d+)/)[1]</js>")).isEqualTo("12")
    }

    @Test fun sourceMd5SigningMatchesTheExpectedLowercaseDigest() {
        val engine = SourceEngine(JsRuntime(strict = true)).setContent("")
        assertThat(engine.evaluateJs("java.md5Encode('abc')", null)).isEqualTo("900150983cd24fb0d6963f7d28e17f72")
        assertThat(engine.evaluateJs("java.md5Encode16('abc')", null)).isEqualTo("3cd24fb0d6963f7d")
    }

    @Test fun implicitJsonRulesWorkWithoutChangingExplicitCssOrHtmlNodeIdentity() {
        val engine = SourceEngine().setContent("""{"data":{"content":[{"name":"节目"}]}}""")
        val item = engine.getElementList("data.content").single()
        assertThat(engine.fork(item).getString("name")).isEqualTo("节目")
        assertThat(engine.getElementList("@css:data.content")).isEmpty()
        val html = SourceEngine().setContent("<a href='/episode'>节目</a>")
        assertThat(html.fork(html.getElementList("a").single()).getString("href")).isEqualTo("/episode")
    }

    @Test fun jsObjectArraysAndSubsequentJsonPathsRetainJsonRatherThanJavaMapText() {
        val engine = SourceEngine(JsRuntime(strict = true)).setContent("[]")
        val nodes = engine.getElementList("@js:([{name:'节目', url:'/audio'}])")
        assertThat(engine.fork(nodes.single()).getString("name")).isEqualTo("节目")
        assertThat(engine.getStringList("<js>JSON.stringify([{name:'一'},{name:'二'}])</js>$[*].name"))
            .containsExactly("一", "二").inOrder()
    }
}
