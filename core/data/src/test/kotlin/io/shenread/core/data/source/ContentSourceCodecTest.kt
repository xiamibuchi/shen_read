package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.source.groups
import io.shenread.core.model.source.withGroups
import org.junit.Test

class ContentSourceCodecTest {
    @Test fun articleStylesIconsAndMultipleGroupMembershipRoundTripWithoutLosingExtensions() {
        for (style in 0..4) {
            val source = ContentSourceCodec.parse(
                """{"sourceUrl":"https://feed.test","sourceIcon":"/icon.png","articleStyle":$style,
                "sourceGroup":"技术, 阅读，技术;工具","customExtension":true}""",
            ).single()
            assertThat(source.articleStyle).isEqualTo(style)
            assertThat(source.groups()).containsExactly("技术", "阅读", "工具").inOrder()
            val changed = source.withGroups(source.groups() + listOf("工具", "稍后阅读"))
            val copy = ContentSourceCodec.parse(ContentSourceCodec.encode(changed, true).toString()).single()
            assertThat(copy.sourceIcon).isEqualTo("/icon.png")
            assertThat(copy.groups()).containsExactly("技术", "阅读", "工具", "稍后阅读").inOrder()
            assertThat(copy.rawJson).contains("customExtension")
        }
    }

    @Test fun importPreviewRetainsValidSourcesAndExplainsInvalidOrDuplicateRows() {
        val result = ContentSourceCodec.inspect(
            """[{"sourceUrl":"https://feed.test"},
            {"sourceUrl":"file:///local"},{"sourceUrl":"https://feed.test"}]""",
        )
        assertThat(result.sources).hasSize(1)
        assertThat(result.issues).hasSize(2)
        assertThat(result.issues.last()).contains("重复")
    }

    @Test fun formRoundTripPreservesUnknownRulesAndPortableExportExcludesLocalPreferences() {
        val source = ContentSourceCodec.parse(
            """{"sourceUrl":"https://feed.test/rss","sourceName":"资讯",
            "unknown":{"nested":[1,2]},"sourceGroup":"技术","customOrder":3}""",
        ).single()
            .copy(autoUpdate = false, pinned = true, intervalHours = 6, wifiOnly = false)
        val saved = ContentSourceCodec.parse(ContentSourceCodec.encode(source).toString()).single()
        assertThat(saved.autoUpdate).isFalse()
        assertThat(saved.wifiOnly).isFalse()
        assertThat(saved.pinned).isTrue()
        assertThat(saved.intervalHours).isEqualTo(6)
        val exported = ContentSourceCodec.encode(saved, true)
        assertThat(exported.has("unknown")).isTrue()
        assertThat(exported.has("_shenread")).isFalse()
        assertThat(exported.get("sourceGroup").asString).isEqualTo("技术")
    }

    @Test(expected = IllegalArgumentException::class)
    fun duplicateSourcesCannotOverwriteEachOtherDuringImport() {
        ContentSourceCodec.parse("""[{"sourceUrl":"https://feed.test"},{"sourceUrl":"https://feed.test"}]""")
    }
}
