package io.shenread.core.data.repository

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class SourceBackupFormatTest {
    private val source = """[{"bookSourceUrl":"https://source.invalid","bookSourceName":"源","enabled":false,
        "bookSourceGroup":"分组","unknown":{"nested":[1,2]},"ruleContent":{"content":"@js:doNotExecute()"}}]"""

    @Test fun rulesUnknownFieldsAndDisabledStateRoundTripWithoutExecutingScripts() {
        val value = SourceBackupFormat.create(SourceBackupFormat.sources(source))
        assertEquals(value, SourceBackupFormat.decode(SourceBackupFormat.encode(value)))
        assertFalse(value.sources[0].asJsonObject["enabled"].asBoolean)
        assertTrue(value.sources[0].asJsonObject.has("unknown"))
    }

    @Test fun payloadChangesFailDigestValidation() {
        val text = SourceBackupFormat.encode(SourceBackupFormat.create(SourceBackupFormat.sources(source)))
        assertThrows(IllegalArgumentException::class.java) {
            SourceBackupFormat.decode(text.replace("@js:doNotExecute()", "changed"))
        }
    }

    @Test fun aBookArchiveCannotBeImportedAsSources() {
        assertThrows(IllegalArgumentException::class.java) {
            SourceBackupFormat.decode("""{"archiveType":"shenread-book","version":1}""")
        }
    }

    @Test fun duplicateSourceUrlsAndMalformedEnabledFlagsRejectTheWholeArchive() {
        val array = JsonParser.parseString(source).asJsonArray
        array.add(array[0].deepCopy())
        assertThrows(IllegalArgumentException::class.java) { SourceBackupFormat.sources(array.toString()) }
        assertThrows(IllegalArgumentException::class.java) {
            SourceBackupFormat.sources(source.replace("false", "\"false\""))
        }
    }

    @Test fun canonicalSourceOrderingMakesLocalRevisionIndependentOfDatabaseOrder() {
        val first = JsonParser.parseString(source).asJsonArray[0].asJsonObject
        val second = first.deepCopy().apply { addProperty("bookSourceUrl", "https://another.invalid") }
        val a = SourceBackupFormat.sources("[$first,$second]")
        val b = SourceBackupFormat.sources("[$second,$first]")
        assertEquals(SourceBackupFormat.revision(a), SourceBackupFormat.revision(b))
    }

    @Test fun emptyArchivesAreValidAndExcessiveDepthIsRejectedBeforeParsing() {
        val value = SourceBackupFormat.create(SourceBackupFormat.sources("[]"))
        assertEquals(0, SourceBackupFormat.decode(SourceBackupFormat.encode(value)).sources.size())
        assertThrows(IllegalArgumentException::class.java) {
            SourceBackupFormat.sources("[".repeat(80) + "]".repeat(80))
        }
    }

    @Test fun pathTraversalAndFutureArchiveVersionsAreRejected() {
        assertFalse(SourceBackupFormat.validId("../escape"))
        val text = SourceBackupFormat.encode(SourceBackupFormat.create(SourceBackupFormat.sources(source)))
        assertThrows(IllegalArgumentException::class.java) {
            SourceBackupFormat.decode(text.replace("\"version\":1", "\"version\":2"))
        }
    }
}
