package io.shenread.feature.source

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceEditorDraftTest {
    @Test fun fieldEditingAndFormattingPreserveUnknownRulesAndOtherSections() {
        val json = """{"bookSourceUrl":"https://fixture.test","custom":{"v":1},
            "ruleSearch":{"name":"old","customRule":{"a":true}},"ruleToc":{"chapterList":"keep"}}"""
        val changed = SourceEditorDraft.update(json, SourceEditorSection.SEARCH, "name", "a@text")
        val original = SourceEditorDraft.parse(json)
        val parsed = SourceEditorDraft.parse(SourceEditorDraft.format(changed))
        assertEquals(original["custom"], parsed["custom"])
        assertEquals(original["ruleToc"], parsed["ruleToc"])
        val rules = parsed["ruleSearch"] as JsonObject
        assertEquals(JsonPrimitive("a@text"), rules["name"])
        assertEquals((original["ruleSearch"] as JsonObject)["customRule"], rules["customRule"])
    }

    @Test fun templatesFillOnlyEmptyFieldsAndSupportLegacyStringRules() {
        val json = """{"bookSourceUrl":"https://fixture.test",
            "ruleSearch":"{\"name\":\"mine\",\"author\":\"\",\"unknown\":7}"}"""
        val changed = SourceEditorDraft.template(json, SourceEditorSection.SEARCH, false)
        val rules = SourceEditorDraft.fields(SourceEditorDraft.parse(changed), SourceEditorSection.SEARCH)
        assertEquals(JsonPrimitive("mine"), rules["name"])
        assertEquals(JsonPrimitive("class.author@text"), rules["author"])
        assertEquals(JsonPrimitive(7), rules["unknown"])
        assertTrue(rules.containsKey("bookList"))
        assertFalse(SourceEditorDraft.parse(json)["ruleSearch"] is JsonObject)
    }

    @Test fun invalidJsonHasLineAndColumnAndWrongRuleShapeCannotBeSilentlyReplaced() {
        val broken = """
            |{
            |"bookSourceUrl": }
        """.trimMargin()
        val error = runCatching { SourceEditorDraft.parse(broken) }.exceptionOrNull()!!
        val location = SourceEditorDraft.errorLocation(broken, error)
        assertTrue(location.contains("行"))
        assertTrue(location.contains("列"))
        val wrongShape = """{"ruleContent":["keep"]}"""
        assertTrue(
            runCatching {
                SourceEditorDraft.update(wrongShape, SourceEditorSection.CONTENT, "content", "h1@text")
            }.isFailure,
        )
        assertEquals("[\"keep\"]", SourceEditorDraft.parse(wrongShape)["ruleContent"].toString())
    }

    @Test fun booleanAndNumericSettingsKeepTheirJsonTypes() {
        val initial = """{"bookSourceUrl":"https://fixture.test"}"""
        val withType = SourceEditorDraft.update(initial, SourceEditorSection.BASIC, "bookSourceType", "2")
        val changed = SourceEditorDraft.update(withType, SourceEditorSection.BASIC, "enabledExplore", "false")
        val root = SourceEditorDraft.parse(changed)
        assertEquals(JsonPrimitive(2), root["bookSourceType"])
        assertEquals(JsonPrimitive(false), root["enabledExplore"])
        assertTrue(
            runCatching {
                SourceEditorDraft.update(initial, SourceEditorSection.BASIC, "weight", "abc")
            }.isFailure,
        )
    }
}
