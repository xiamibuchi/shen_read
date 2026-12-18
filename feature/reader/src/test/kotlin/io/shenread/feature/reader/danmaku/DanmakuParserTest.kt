package io.shenread.feature.reader.danmaku

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DanmakuParserTest {
    @Test
    fun parsesSortedSupportedEntriesAndClampsText() {
        val long = "x".repeat(DanmakuParser.MAX_TEXT_CODE_POINTS + 20)
        val xml = """<i><d p="2,1,25,16711680">later</d><d p="0.5,4,80,65280">$long</d><d p="3,9,25,0">skip</d></i>"""
        val result = DanmakuParser.parse(xml)
        assertThat(result.map { it.timeMs }).containsExactly(500L, 2000L).inOrder()
        assertThat(
            result[0].text.codePointCount(0, result[0].text.length),
        ).isEqualTo(DanmakuParser.MAX_TEXT_CODE_POINTS)
        assertThat(result[0].mode).isEqualTo(4)
    }

    @Test
    fun rejectsDoctypeAndOversizedPayload() {
        assertThat(
            DanmakuParser.parse("<!DOCTYPE i [<!ENTITY x SYSTEM 'file:///secret'>]><i><d p=\"0,1,25,0\">&x;</d></i>"),
        ).isEmpty()
        assertThat(DanmakuParser.parse("x".repeat(DanmakuParser.MAX_XML_BYTES + 1))).isEmpty()
    }

    @Test
    fun malformedEntriesDoNotDiscardValidEntries() {
        val result = DanmakuParser.parse("""<i><d p="bad,1">bad</d><d p="1,2,25,16777215">ok</d></i>""")
        assertThat(result).hasSize(1)
        assertThat(result.single().text).isEqualTo("ok")
    }
}
