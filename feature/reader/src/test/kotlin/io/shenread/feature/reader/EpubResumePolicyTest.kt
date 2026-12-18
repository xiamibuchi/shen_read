package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.ReadingLocator
import org.junit.Test

class EpubResumePolicyTest {
    private val order = listOf(EpubLocation("one.xhtml"), EpubLocation("two.xhtml"))
    private val saved = ReadingLocator("v1", 0, 1, resource = "epub-v1", epub = EpubLocation("two.xhtml"))

    @Test fun freshBookAndCompatibleResourceResumeWithoutPrompt() {
        assertThat(EpubResumePolicy.needsConfirmation(null, "v1", order)).isFalse()
        assertThat(EpubResumePolicy.needsConfirmation(saved, "v1", order)).isFalse()
        val fragment = saved.copy(epub = EpubLocation("two.xhtml#note"))
        assertThat(EpubResumePolicy.needsConfirmation(fragment, "v1", order)).isFalse()
    }

    @Test fun changedOrMissingRevisionAndWrongResourceRequireAnExplicitDecision() {
        assertThat(EpubResumePolicy.needsConfirmation(saved, "v2", order)).isTrue()
        assertThat(EpubResumePolicy.needsConfirmation(saved.copy(revision = ""), "v1", order)).isTrue()
        assertThat(EpubResumePolicy.needsConfirmation(saved.copy(resource = "txt"), "v1", order)).isTrue()
    }

    @Test fun missingOrUnknownHrefIsNotSilentlyResetToTheFirstResource() {
        assertThat(EpubResumePolicy.needsConfirmation(saved.copy(epub = null), "v1", order)).isTrue()
        assertThat(EpubResumePolicy.needsConfirmation(saved.copy(epub = EpubLocation("")), "v1", order)).isTrue()
        assertThat(
            EpubResumePolicy.needsConfirmation(saved.copy(epub = EpubLocation("removed.xhtml")), "v1", order),
        ).isTrue()
        assertThat(
            EpubResumePolicy.needsConfirmation(saved.copy(epub = EpubLocation("TWO.xhtml")), "v1", order),
        ).isTrue()
    }

    @Test fun malformedLegacyNullRevisionRequiresConfirmationInsteadOfCrashing() {
        val legacy = saved.copy()
        ReadingLocator::class.java.getDeclaredField("revision").apply { isAccessible = true }.set(legacy, null)
        assertThat(EpubResumePolicy.needsConfirmation(legacy, "v1", order)).isTrue()
    }

    @Test fun invalidResourceOrBookProgressionIsNotRestoredAutomatically() {
        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.1, 1.1).forEach { invalid ->
            val resource = saved.copy(epub = EpubLocation("two.xhtml", progression = invalid))
            val total = saved.copy(epub = EpubLocation("two.xhtml", totalProgression = invalid))
            assertThat(EpubResumePolicy.needsConfirmation(resource, "v1", order)).isTrue()
            assertThat(EpubResumePolicy.needsConfirmation(total, "v1", order)).isTrue()
        }
        listOf(0.0, 1.0).forEach { valid ->
            val anchor = saved.copy(epub = EpubLocation("two.xhtml", progression = valid, totalProgression = valid))
            assertThat(EpubResumePolicy.needsConfirmation(anchor, "v1", order)).isFalse()
        }
    }
}
