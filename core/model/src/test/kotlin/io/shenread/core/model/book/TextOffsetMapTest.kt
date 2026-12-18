package io.shenread.core.model.book

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TextOffsetMapTest {
    @Test fun composesChangesWithoutLosingUnchangedTextPositions() {
        // abcXYZtail -> abcQtail -> abctail
        val map = TextOffsetMap(listOf(listOf(TextEdit(3, 6, 1)), listOf(TextEdit(3, 4, 0))))
        assertThat(map.toDisplay(6)).isEqualTo(3)
        assertThat(map.toDisplay(8)).isEqualTo(5)
        assertThat(map.toOriginal(5)).isEqualTo(8)
        assertThat(map.toOriginal(3)).isEqualTo(6)
        assertThat(map.toOriginal(3, true)).isEqualTo(6)
    }

    @Test fun expandingReplacementUsesDeterministicBoundaryBias() {
        val map = TextOffsetMap(listOf(listOf(TextEdit(2, 5, 10))))
        assertThat(map.toOriginal(4)).isEqualTo(2)
        assertThat(map.toOriginal(4, true)).isEqualTo(5)
        assertThat(map.toDisplay(5)).isEqualTo(12)
    }

    @Test fun speechChunksRespectEngineLimitAndSurrogates() {
        val text = "😀".repeat(3000) + "。下一句！尾部"
        val chunks = SpeechChunks.split(text, maxLength = 101)
        assertThat(chunks.joinToString("") { it.text }).isEqualTo(text)
        assertThat(chunks.all { it.text.length <= 101 }).isTrue()
        assertThat(
            chunks.none {
                Character.isHighSurrogate(it.text.last()) || Character.isLowSurrogate(it.text.first())
            },
        ).isTrue()
    }
}
