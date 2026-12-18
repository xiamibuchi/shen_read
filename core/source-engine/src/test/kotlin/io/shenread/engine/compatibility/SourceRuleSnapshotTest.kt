package io.shenread.engine.compatibility

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import io.shenread.engine.evaluate.CssRule
import io.shenread.engine.evaluate.JsonPathRule
import io.shenread.engine.evaluate.RegexRule
import io.shenread.engine.evaluate.XPathRule
import io.shenread.engine.grammar.SourceRule
import org.jsoup.Jsoup
import org.junit.Test
import java.security.MessageDigest

/** Fixed outputs verified against the retired reference implementation on 2026-11-14. */
class SourceRuleSnapshotTest {
    @Test
    fun cssSemanticsMatchRecordedOutputs() = checkCases(cases("css"), ::css)

    @Test
    fun xpathSemanticsMatchRecordedOutputs() {
        val document = Jsoup.parse(resource("input.html"))
        checkCases(cases("xpath")) { XPathRule.evaluate(document, it) }
    }

    @Test
    fun jsonPathSemanticsMatchRecordedOutputs() {
        val input = resource("input.json")
        checkCases(cases("json")) { JsonPathRule.evaluate(input, it) }
    }

    @Test
    fun regexSemanticsMatchRecordedOutputs() {
        val input = resource("input.regex.txt")
        checkCases(cases("regex")) { RegexRule.evaluate(input, it) }
    }

    @Test
    fun corpusMatchesRecordedOutputsAndOriginalInput() {
        val snapshot = JsonParser.parseString(resource("corpus.json")).asJsonObject
        val corpus = checkNotNull(javaClass.getResourceAsStream("/corpus-rules.json")).use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(corpus)
            .joinToString("") { "%02x".format(it) }
        assertThat(digest).isEqualTo(snapshot["corpusSha256"].asString)
        assertThat(JsonParser.parseString(corpus.toString(Charsets.UTF_8)).asJsonArray.size())
            .isEqualTo(snapshot["rawRules"].asInt)
        val cases = snapshot.getAsJsonArray("cases")
        assertThat(cases.size()).isEqualTo(snapshot["uniqueRules"].asInt)
        assertThat(cases.map { it.asJsonObject["rule"].asString }.toSet()).hasSize(cases.size())
        val occurrences = cases.map { it.asJsonObject["occurrences"]?.asInt ?: 1 }
        assertThat(occurrences.all { it > 0 }).isTrue()
        assertThat(occurrences.sum()).isEqualTo(snapshot["comparedRules"].asInt)
        assertThat(cases.count { it.asJsonObject.has("referenceException") })
            .isEqualTo(snapshot["uniqueReferenceExceptions"].asInt)
        assertThat(
            cases.filter { it.asJsonObject.has("referenceException") }
                .sumOf { it.asJsonObject["occurrences"]?.asInt ?: 1 },
        )
            .isEqualTo(snapshot["referenceExceptions"].asInt)
        checkCases(cases, ::css)
    }

    private val document = Jsoup.parse(resource("input.html"))

    private fun css(rule: String): List<String> = CssRule.evaluate(document, SourceRule(rule).rule)

    private fun checkCases(cases: JsonArray, evaluate: (String) -> List<String>) {
        cases.forEachIndexed { index, element ->
            val case = element.asJsonObject
            val rule = case["rule"].asString
            val expected = case.getAsJsonArray("expected").map { it.asString }
            assertWithMessage("case %s: %s", index, rule).that(evaluate(rule)).isEqualTo(expected)
        }
    }

    private fun cases(name: String): JsonArray = JsonParser.parseString(resource("$name.json")).asJsonArray

    private fun resource(name: String): String = checkNotNull(javaClass.getResource("/compatibility/$name")).readText()
}
