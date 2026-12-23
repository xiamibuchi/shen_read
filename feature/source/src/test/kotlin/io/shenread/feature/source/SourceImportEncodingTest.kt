package io.shenread.feature.source

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceImportEncodingTest {
    @Test fun validUtf8PreservesLiteralReplacementCharactersAndEscapedQuotes() {
        val json = """[{"bookSourceName":"书源�","exploreUrl":"[{\"title\":\"🔖分类\"}]"}]"""

        assertEquals(json, decodeSourceImportText(json.toByteArray(Charsets.UTF_8)))
    }

    @Test fun invalidUtf8StillFallsBackToGbk() {
        val json = """[{"bookSourceName":"旧版书源"}]"""

        assertEquals(json, decodeSourceImportText(json.toByteArray(charset("GBK"))))
    }
}

