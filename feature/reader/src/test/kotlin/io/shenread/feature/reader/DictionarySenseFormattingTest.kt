package io.shenread.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class DictionarySenseFormattingTest {
    @Test fun `formats numbered pinyin with standard tone placement`() {
        assertEquals("zhǐ yǒu liú guì nǚ lüè ma", numberedPinyin("zhi3 you3 liu2 gui4 nv3 lve4 ma5"))
    }

    @Test fun `separates example and preserves both forms and translation`() {
        val result = formatDictionarySense(
            "it is only if (as in 只有通過治療才能痊愈|只有通过治疗才能痊愈" +
                "[zhi3 you3 tong1 guo4 zhi4 liao2 cai2 neng2 quan2 yu4] \"the only way\")",
        )
        assertEquals("it is only if", result.definition)
        assertEquals(
            "只有通过治疗才能痊愈（繁：只有通過治療才能痊愈）\n" +
                "zhǐ yǒu tōng guò zhì liáo cái néng quán yù\nthe only way",
            result.example,
        )
    }

    @Test fun `formats inline references and leaves unrelated numbers intact`() {
        val result = formatDictionarySense("see 鐘樓區|钟楼区[Zhong1 lou2 Qu1] (314-376)")
        assertEquals("see 钟楼区（繁：鐘樓區）（Zhōng lóu Qū） (314-376)", result.definition)
        assertEquals(null, result.example)
    }
}
