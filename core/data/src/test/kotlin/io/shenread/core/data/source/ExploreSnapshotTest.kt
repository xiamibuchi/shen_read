package io.shenread.core.data.source

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.model.source.BookSource
import io.shenread.core.model.source.ExploreKind
import io.shenread.engine.js.HostServices
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Category and style outputs frozen from the reference decoder, independent of the current parser. */
@RunWith(Parameterized::class)
class ExploreSnapshotTest(private val case: com.google.gson.JsonObject) {
    @Test
    fun categoryFieldsAndStylesMatchRecordedReference() = runTest {
        val expected = case.getAsJsonArray("expected").map { Gson().fromJson(it, ExploreKind::class.java) }
        val source = BookSource("https://source.example", "固定分类", exploreUrl = case["input"].asString)
        val actual = RuleSourceParser(HostServices.Empty).exploreKinds(source).items
        // displayTitle is computed by our UI parser and was not part of the reference model.
        assertEquals(expected.map { it.copy(displayTitle = it.title) }, actual.map { it.copy(displayTitle = it.title) })
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters
        fun cases(): List<Array<Any>> {
            val input = checkNotNull(
                ExploreSnapshotTest::class.java.getResource("/explore/compatibility-snapshots.json"),
            )
                .readText()
            return JsonParser.parseString(input).asJsonArray.map { arrayOf(it.asJsonObject) }
        }
    }
}
