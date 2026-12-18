package io.shenread.engine.font

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * TrueType 字体解析器测试。
 *
 * 测试字体 `number.ttf` 复制自旧项目 `app/src/main/assets/font/number.ttf`，
 * 其中 `0`~`9` 被映射到 glyph 1~10。
 */
class QueryTrueTypeFontTest {

    private fun loadFont(): ByteArray {
        val stream = checkNotNull(javaClass.getResourceAsStream("/number.ttf")) {
            "测试字体 number.ttf 不存在"
        }
        return stream.use { it.readBytes() }
    }

    @Test
    fun `empty data does not crash`() {
        val font = QueryTrueTypeFont(ByteArray(0))

        assertThat(font.getGlyfIdByUnicode(ZERO)).isEqualTo(0)
        assertThat(font.getGlyfByUnicode(ZERO)).isNull()
        assertThat(font.getUnicode(ZERO_GLYPH_ID)).isEqualTo(0)
        assertThat(font.getUnicode(null as String?)).isEqualTo(0)
    }

    @Test
    fun `illegal data does not crash`() {
        val font = QueryTrueTypeFont(ByteArray(64) { (it * MAGIC_MULTIPLIER).toByte() })

        assertThat(font.getGlyfIdByUnicode(ZERO)).isEqualTo(0)
        assertThat(font.getUnicode(ZERO_GLYPH_ID)).isEqualTo(0)
    }

    @Test
    fun `truncated table directory does not crash`() {
        val source = loadFont()
        val truncated = source.copyOf(TRUNCATED_PREFIX_SIZE)
        val font = QueryTrueTypeFont(truncated)

        assertThat(font.getGlyfIdByUnicode(ZERO)).isEqualTo(0)
        assertThat(font.getUnicode(ZERO_GLYPH_ID)).isEqualTo(0)
    }

    @Test
    fun `known unicode maps to expected glyph id`() {
        val font = QueryTrueTypeFont(loadFont())

        assertThat(font.getGlyfIdByUnicode('0'.code)).isEqualTo(ZERO_GLYPH_ID)
        assertThat(font.getGlyfIdByUnicode('1'.code)).isEqualTo(ONE_GLYPH_ID)
        assertThat(font.getGlyfIdByUnicode('5'.code)).isEqualTo(FIVE_GLYPH_ID)
        assertThat(font.getGlyfIdByUnicode('9'.code)).isEqualTo(NINE_GLYPH_ID)
    }

    @Test
    fun `unknown unicode returns zero`() {
        val font = QueryTrueTypeFont(loadFont())

        assertThat(font.getGlyfIdByUnicode('A'.code)).isEqualTo(0)
        assertThat(font.getGlyfByUnicode('A'.code)).isNull()
    }

    @Test
    fun `glyph outline reverse lookup returns original unicode`() {
        val font = QueryTrueTypeFont(loadFont())

        val glyph = font.getGlyfByUnicode('0'.code)
        assertThat(glyph).isNotNull()
        assertThat(font.getUnicode(glyph)).isEqualTo('0'.code)
        assertThat(font.getUnicode(ZERO_GLYPH_ID)).isEqualTo('0'.code)
    }

    @Test
    fun `glyph reverse lookup with missing glyph returns zero`() {
        val font = QueryTrueTypeFont(loadFont())

        assertThat(font.getUnicode(null as String?)).isEqualTo(0)
        assertThat(font.getUnicode("not-a-glyph")).isEqualTo(0)
        assertThat(font.getUnicode(MISSING_GLYPH_ID)).isEqualTo(0)
    }

    @Test
    fun `blank unicode detection matches old implementation`() {
        val font = QueryTrueTypeFont(ByteArray(0))

        assertThat(font.isBlankUnicode(0x0009)).isTrue()
        assertThat(font.isBlankUnicode(0x0020)).isTrue()
        assertThat(font.isBlankUnicode(0x00A0)).isTrue()
        assertThat(font.isBlankUnicode(0x2002)).isTrue()
        assertThat(font.isBlankUnicode(0x2003)).isTrue()
        assertThat(font.isBlankUnicode(0x2007)).isTrue()
        assertThat(font.isBlankUnicode(0x200A)).isTrue()
        assertThat(font.isBlankUnicode(0x200B)).isTrue()
        assertThat(font.isBlankUnicode(0x200C)).isTrue()
        assertThat(font.isBlankUnicode(0x200D)).isTrue()
        assertThat(font.isBlankUnicode(0x202F)).isTrue()
        assertThat(font.isBlankUnicode(0x205F)).isTrue()
        assertThat(font.isBlankUnicode('0'.code)).isFalse()
        assertThat(font.isBlankUnicode('\n'.code)).isFalse()
    }

    private companion object {
        const val ZERO = 0x30
        const val ZERO_GLYPH_ID = 1
        const val ONE_GLYPH_ID = 2
        const val FIVE_GLYPH_ID = 6
        const val NINE_GLYPH_ID = 10
        const val MISSING_GLYPH_ID = 999
        const val MAGIC_MULTIPLIER = 31
        const val TRUNCATED_PREFIX_SIZE = 40
    }
}
