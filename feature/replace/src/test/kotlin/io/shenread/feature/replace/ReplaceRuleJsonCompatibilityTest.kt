package io.shenread.feature.replace

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ReplaceRuleJsonCompatibilityTest {
    @Test fun legacyDefaultsScopeTimeoutAndBothOrderNamesRoundTrip() {
        val rules = ReplaceRuleJson.parse(
            """[
            {"name":"甲","pattern":"a+","scope":"甲书","excludeScope":"https://x",
             "timeoutMillisecond":45,"order":7},
            {"name":"乙","pattern":"b","sortOrder":3,"isRegex":false,"scopeSourceUrl":"https://site"}
        ]""",
        )
        assertThat(rules[0].isRegex).isTrue()
        assertThat(rules[0].sortOrder).isEqualTo(7)
        assertThat(rules[0].scope).isEqualTo("甲书")
        assertThat(rules[0].excludeScope).isEqualTo("https://x")
        assertThat(rules[0].timeoutMillisecond).isEqualTo(45)
        assertThat(rules[1].sortOrder).isEqualTo(3)
        assertThat(rules[1].isRegex).isFalse()
        assertThat(ReplaceRuleJson.parse(ReplaceRuleJson.encode(rules))).isEqualTo(rules)
    }
}
