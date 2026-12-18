package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.LanProgressBook
import io.shenread.core.contracts.repository.LanProgressLink
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class LanProgressCompatibilityTest {
    private val original = LanProgressBook("local-id", "同名书", "txt", "a".repeat(64), "revision")

    @Test fun independentImportsOfTheSameOriginalMayHaveDifferentBookIdsAndTitles() {
        LanProgressCompatibility.requireMatch(original, original.copy(id = "remote-id", title = "用户改名"))
    }

    @Test fun matchingTitlesNeverAssociateDifferentOriginalsOrFormats() {
        assertThrows(IllegalArgumentException::class.java) {
            LanProgressCompatibility.requireMatch(original, original.copy(originalHash = "b".repeat(64)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LanProgressCompatibility.requireMatch(original, original.copy(format = "epub"))
        }
    }

    @Test fun anEncodingOrCorrectionRevisionDifferenceBlocksProgressEvenForTheSameOriginal() {
        assertThrows(IllegalArgumentException::class.java) {
            LanProgressCompatibility.requireMatch(original, original.copy(revision = "corrected-revision"))
        }
    }

    @Test fun aNewAssociationNeverEnablesSynchronizationImplicitly() {
        assertFalse(LanProgressLink("device", "book", "标题", original).enabled)
    }
}
