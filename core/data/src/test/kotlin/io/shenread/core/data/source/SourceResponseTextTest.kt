package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.charset.Charset

class SourceResponseTextTest {
    @org.junit.Test fun binaryResponseDoesNotDecodeOrDropNonTextBytes() {
        com.google.common.truth.Truth.assertThat(
            SourceResponseText.decode(byteArrayOf(0, -1, -128), Charsets.UTF_8, null, asHex = true),
        ).isEqualTo("00ff80")
    }

    @Test fun legacyHtmlMetaCharsetIsRespectedWhenHttpDoesNotSpecifyOne() {
        val html = "<html><meta http-equiv='Content-Type' content='text/html; charset=gb2312'><h1>三体</h1></html>"
        assertThat(SourceResponseText.decode(html.toByteArray(Charset.forName("GB2312")), null, null))
            .isEqualTo(html)
    }

    @Test fun bomOverridesHeadersAndHttpCharsetOverridesTheRequestPreference() {
        assertThat(SourceResponseText.decode("\uFEFF三体".toByteArray(Charsets.UTF_16LE), Charsets.UTF_8, null))
            .isEqualTo("三体")
        assertThat(SourceResponseText.decode("三体".toByteArray(), Charsets.UTF_8, "GB2312")).isEqualTo("三体")
    }
}
