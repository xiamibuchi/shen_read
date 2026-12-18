package io.shenread.core.domain.usecase

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.mockk
import io.shenread.core.contracts.repository.ReplaceRuleRepository
import io.shenread.core.model.settings.ReplaceRule
import kotlinx.coroutines.test.runTest
import org.junit.Test

class ReplacementCompatibilityTest {
    @Test fun bookScopeAndExclusionHaveTheSameEffectInVisibleTextAndMappings() = runTest {
        val repository = mockk<ReplaceRuleRepository>()
        val scoped = ReplaceRule(
            name = "限定",
            pattern = "广告",
            scope = "甲书,https://other.test",
            excludeScope = "乙书",
        )
        coEvery { repository.getEnabledFor(any()) } returns listOf(scoped)
        val apply = ApplyReplaceRulesUseCase(repository)
        assertThat(apply("广告正文", "https://site.test", bookName = "甲书")).isEqualTo("正文")
        assertThat(apply.withMapping("广告正文", "https://site.test", "甲书").first).isEqualTo("正文")
        assertThat(apply.withMapping("广告正文", "https://other.test", "乙书").first).isEqualTo("广告正文")
        assertThat(apply.hasContentRules("https://site.test", "不相关的书")).isFalse()
        assertThat(scoped.copy(scope = null, scopeSourceUrl = "one").appliesTo("two", "甲书")).isFalse()
    }

    @Test(timeout = 3000)
    fun catastrophicRuleTimesOutWithoutCommittingPartialTextOrMapping() = runTest {
        val repository = mockk<ReplaceRuleRepository>()
        val bad = ReplaceRule(
            name = "回溯",
            pattern = "(a+)+$",
            replacement = "bad",
            isRegex = true,
            timeoutMillisecond = 1,
        )
        coEvery { repository.getEnabledFor(any()) } returns listOf(
            bad,
            ReplaceRule(name = "下一条", pattern = "!", replacement = "尾"),
        )
        val text = "a".repeat(20_000) + "!"
        val apply = ApplyReplaceRulesUseCase(repository)
        assertThat(apply.applyOne(text, bad)).isEqualTo(text)
        val (result, mapping) = apply.withMapping(text, "source")
        assertThat(result).isEqualTo("a".repeat(20_000) + "尾")
        assertThat(mapping.toOriginal(20_000)).isEqualTo(20_000)
    }
}
