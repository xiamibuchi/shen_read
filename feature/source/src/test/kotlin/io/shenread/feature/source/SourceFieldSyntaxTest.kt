package io.shenread.feature.source

import org.junit.Assert.assertEquals
import org.junit.Test

class SourceFieldSyntaxTest {
    @Test fun fieldModesSeparatePlainMetadataFromScriptsAndStructuredRules() {
        assertEquals(SourceSyntax.PLAIN, sourceFieldSyntax(SourceEditorSection.BASIC, "bookSourceName"))
        assertEquals(SourceSyntax.JAVASCRIPT, sourceFieldSyntax(SourceEditorSection.CONTENT, "webJs"))
        assertEquals(SourceSyntax.AUTO, sourceFieldSyntax(SourceEditorSection.NETWORK, "header"))
        assertEquals(SourceSyntax.RULE, sourceFieldSyntax(SourceEditorSection.SEARCH, "bookList"))
    }
}
