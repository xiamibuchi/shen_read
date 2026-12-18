package io.shenread.feature.settings

import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.data.dictionary.DictionaryOffer
import io.shenread.core.data.dictionary.InstalledDictionary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DictionarySettingsLayoutTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun loadingShowsOneStatusUntilTheCatalogArrives() {
        show(DictionarySettingsState(installed = emptyList()))

        compose.onNodeWithText("正在获取词典列表…").assertIsDisplayed()
        compose.onNodeWithText("下载").assertDoesNotExist()
        compose.onNodeWithText("导入").assertIsDisplayed()
    }

    @Test fun failedCatalogOffersRetryAndKeepsInstalledDictionaries() {
        var retried = 0
        show(
            DictionarySettingsState(
                installed = listOf(InstalledDictionary("zh-zh", "汉汉", "abc", 4)),
                catalog = DictionaryCatalogStatus.FAILED,
            ),
            onRefresh = { retried++ },
        )

        compose.onNodeWithText("已安装 v4").assertIsDisplayed()
        compose.onNodeWithText("检查更新失败").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.runOnIdle { assertEquals(1, retried) }
    }

    @Test fun downloadShowsFormattedMetadataAndSharesTheImportAlignment() {
        val offer = DictionaryOffer("zh-zh", 4, 2_591_524, "abc", "https://example.test/dictionary.mdx")
        show(
            DictionarySettingsState(
                installed = emptyList(),
                offers = mapOf(offer.id to offer),
                catalog = DictionaryCatalogStatus.READY,
            ),
        )

        val size = Formatter.formatFileSize(compose.activity, offer.bytes)
        compose.onNodeWithText("v4 · $size").assertIsDisplayed()
        val heading = compose.onNodeWithText("官方词典").fetchSemanticsNode().boundsInRoot
        val dictionary = compose.onNodeWithText("汉汉").fetchSemanticsNode().boundsInRoot
        val download = compose.onNodeWithText("下载", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val import = compose.onNodeWithText("导入", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(heading.left, dictionary.left, 1f)
        assertEquals(download.center.x, import.center.x, 1f)
    }

    @Test fun downloadAndInstallationDisplayTheirCurrentStage() {
        val downloading = androidx.compose.runtime.mutableStateOf<DictionaryDownloadStatus>(
            DictionaryDownloadStatus.Downloading(47),
        )
        val offer = DictionaryOffer("zh-zh", 4, 2_591_524, "abc", "https://example.test/dictionary.mdx")
        compose.setContent {
            DictionarySettingsContent(
                DictionarySettingsState(
                    installed = emptyList(),
                    catalog = DictionaryCatalogStatus.READY,
                    offers = mapOf(offer.id to offer),
                    downloads = mapOf(offer.id to downloading.value),
                ),
                onRefresh = {},
                onImport = {},
                onDownload = {},
                onRemove = {},
            )
        }

        compose.onNodeWithText("正在下载 47%").assertIsDisplayed()
        compose.onNodeWithText("下载").assertDoesNotExist()
        compose.runOnIdle { downloading.value = DictionaryDownloadStatus.Installing }
        compose.onNodeWithText("正在安装…").assertIsDisplayed()
    }

    @Test fun failedUpdateKeepsOldVersionAndCanRetryFromTheRow() {
        val offer = DictionaryOffer("zh-zh", 5, 2_591_524, "new", "https://example.test/dictionary.mdx")
        var retried: DictionaryOffer? = null
        show(
            DictionarySettingsState(
                installed = listOf(InstalledDictionary(offer.id, "汉汉", "old", 4)),
                offers = mapOf(offer.id to offer),
                catalog = DictionaryCatalogStatus.READY,
                downloads = mapOf(offer.id to DictionaryDownloadStatus.Failed(installing = false)),
            ),
            onDownload = { retried = it },
        )

        compose.onNodeWithText("已安装 v4 · 下载失败").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.runOnIdle { assertEquals(offer, retried) }
    }

    @Test fun installedDictionaryUsesTheCompactSharedMenu() {
        var removed: String? = null
        show(
            DictionarySettingsState(
                installed = listOf(InstalledDictionary("en-zh", "英汉", "old", 4)),
                catalog = DictionaryCatalogStatus.READY,
            ),
            onRemove = { removed = it },
        )

        compose.onNodeWithContentDescription("英汉 的更多操作").performClick()
        compose.onNodeWithTag("more-menu-panel").assertIsDisplayed()
            .assertWidthIsEqualTo(128.dp).assertHeightIsEqualTo(48.dp)
        compose.onNodeWithText("移除").performClick()
        compose.onNodeWithTag("more-menu-panel").assertDoesNotExist()
        compose.runOnIdle { assertEquals("en-zh", removed) }
    }

    private fun show(
        state: DictionarySettingsState,
        onRefresh: () -> Unit = {},
        onDownload: (DictionaryOffer) -> Unit = {},
        onRemove: (String) -> Unit = {},
    ) {
        compose.setContent {
            DictionarySettingsContent(state, onRefresh, onImport = {}, onDownload = onDownload, onRemove = onRemove)
        }
    }
}
