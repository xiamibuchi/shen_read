package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * `java.*` 纯算法部分的测试。
 *
 * 这些函数不依赖宿主能力，是书源里使用频率最高的一类（base64 解密、
 * 编码转换、章节名归一化）。算法必须与旧实现逐字节一致，
 * 否则解密出来的正文就是乱码。
 */
class JsBridgeTest {

    private val bridge = JsBridge()

    // ── base64 ──────────────────────────────────────────────────

    @Test
    fun `base64 round trip`() {
        val encoded = bridge.base64Encode("剑来")
        assertThat(encoded).isEqualTo("5YmR5p2l")
        assertThat(bridge.base64Decode(encoded)).isEqualTo("剑来")
    }

    @Test
    fun `base64 decode handles invalid input`() {
        assertThat(bridge.base64DecodeToByteArray("!!!not-base64!!!")).isNull()
        assertThat(bridge.base64Decode(null)).isEmpty()
    }

    // ── hex ─────────────────────────────────────────────────────

    @Test
    fun `hex round trip`() {
        val hex = bridge.hexEncodeToString("abc")
        assertThat(hex).isEqualTo("616263")
        assertThat(bridge.hexDecodeToString(hex)).isEqualTo("abc")
    }

    @Test
    fun `hex decode tolerates separators`() {
        assertThat(bridge.hexDecodeToString("61-62-63")).isEqualTo("abc")
    }

    // ── charset ─────────────────────────────────────────────────

    @Test
    fun `string bytes round trip with gbk`() {
        val bytes = bridge.strToBytes("剑来", "GBK")
        assertThat(bytes.size).isEqualTo(4)
        assertThat(bridge.bytesToStr(bytes, "GBK")).isEqualTo("剑来")
    }

    @Test
    fun `unknown charset falls back to utf8`() {
        assertThat(bridge.bytesToStr(bridge.strToBytes("a", "no-such-charset"))).isEqualTo("a")
    }

    // ── 中文数字 ────────────────────────────────────────────────

    @Test
    fun `chinese numerals`() {
        assertThat(bridge.chineseNumToInt("一")).isEqualTo(1)
        assertThat(bridge.chineseNumToInt("十")).isEqualTo(10)
        assertThat(bridge.chineseNumToInt("十二")).isEqualTo(12)
        assertThat(bridge.chineseNumToInt("一百二十三")).isEqualTo(123)
        assertThat(bridge.chineseNumToInt("一千零二十五")).isEqualTo(1025)
        assertThat(bridge.chineseNumToInt("两千")).isEqualTo(2000)
    }

    @Test
    fun `digit by digit reading`() {
        // 逐位读法：一零二五 = 1025
        assertThat(bridge.chineseNumToInt("一零二五")).isEqualTo(1025)
    }

    @Test
    fun `toNumChapter normalizes chapter title`() {
        assertThat(bridge.toNumChapter("第一百二十三章")).isEqualTo("第123章")
        assertThat(bridge.toNumChapter("第12章")).isEqualTo("第12章")
        assertThat(bridge.toNumChapter("没有章节号")).isEqualTo("没有章节号")
        assertThat(bridge.toNumChapter(null)).isNull()
    }

    // ── URL ─────────────────────────────────────────────────────

    @Test
    fun `toURL splits components`() {
        val url = bridge.toURL("https://a.com:8443/path/x?q=1#f")
        assertThat(url.protocol).isEqualTo("https")
        assertThat(url.host).isEqualTo("a.com")
        assertThat(url.port).isEqualTo(8443)
        assertThat(url.path).isEqualTo("/path/x")
        assertThat(url.query).isEqualTo("q=1")
        assertThat(url.ref).isEqualTo("f")
    }

    @Test
    fun `toURL resolves relative against base`() {
        val url = bridge.toURL("/b/2", "https://a.com/x/1")
        assertThat(url.host).isEqualTo("a.com")
        assertThat(url.path).isEqualTo("/b/2")
    }

    // ── 其它纯函数 ──────────────────────────────────────────────

    @Test
    fun `tick counts per name`() {
        assertThat(bridge.tick("a")).isEqualTo(1)
        assertThat(bridge.tick("a")).isEqualTo(2)
        assertThat(bridge.tick("b")).isEqualTo(1)
    }

    @Test
    fun `timeFormat is stable for fixed epoch`() {
        val formatted = bridge.timeFormat(0)
        assertThat(formatted).contains("19")
    }

    @Test
    fun `randomUUID is unique`() {
        assertThat(bridge.randomUUID()).isNotEqualTo(bridge.randomUUID())
    }

    @Test
    fun `empty host returns safe defaults instead of throwing`() {
        // 关键兼容性保证：宿主未接入时，函数必须存在且返回可判空的值
        assertThat(bridge.webView(null, null, null)).isNull()
        assertThat(bridge.getVerificationCode("x")).isEmpty()
        assertThat(bridge.getCookie("t")).isEmpty()
        assertThat(bridge.readFile("/nope")).isNull()
        assertThat(bridge.deleteFile("/nope")).isFalse()
        assertThat(bridge.unzipFile("/nope.zip")).isEmpty()
        assertThat(bridge.getReadBookConfigMap()).isEmpty()
    }
}
