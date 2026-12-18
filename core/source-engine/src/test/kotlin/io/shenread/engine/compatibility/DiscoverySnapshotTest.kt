package io.shenread.engine.compatibility

import com.google.gson.JsonParser
import io.shenread.engine.SourceEngine
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Offline list extraction, including nested nodes, empty names and relative links. */
@RunWith(Parameterized::class)
class DiscoverySnapshotTest(private val case: com.google.gson.JsonObject) {
    @Test
    fun extractedNamesAndUrlsMatchRecordedReference() {
        val actual = SourceEngine().setContent(case["input"].asString)
            .getElementList(case["listRule"].asString).map { element ->
                val parser = SourceEngine().setContent(element)
                listOf(parser.getString(case["nameRule"].asString), parser.getString(case["urlRule"].asString))
            }
        val expected = case.getAsJsonArray("expected").map { row -> row.asJsonArray.map { it.asString } }
        assertEquals(case["name"].asString, expected, actual)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters
        fun cases(): List<Array<Any>> {
            val input = checkNotNull(DiscoverySnapshotTest::class.java.getResource("/compatibility/discovery.json"))
                .readText()
            return JsonParser.parseString(input).asJsonArray.map { arrayOf(it.asJsonObject) }
        }
    }
}
