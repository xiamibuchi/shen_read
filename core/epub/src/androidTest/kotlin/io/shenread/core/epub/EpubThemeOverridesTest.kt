package io.shenread.core.epub

import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.model.settings.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.resume

class EpubThemeOverridesTest {
    @Test fun normalProseUsesUserSettingsWhileAsideKeepsItsRelativeSize() = withPage { view ->
        val settings =
            ReaderSettings(textSizeSp = 22f, background = ReaderBackgroundPresets.night, paragraphSpacingEm = 1.5f)
        evaluate(view, EpubThemeOverrides.script(settings))
        val result = styles(view)
        assertEquals("rgba(0, 0, 0, 0)", result.getString("cardBackground"))
        assertEquals("none", result.getString("gradient"))
        assertEquals("rgb(176, 176, 176)", result.getString("cardColor"))
        assertEquals(22.0 * 9 / 16, result.getString("cardSize").removeSuffix("px").toDouble(), .01)
        assertEquals("44px", result.getString("indent"))
        assertEquals("0px", result.getString("before"))
        assertEquals("33px", result.getString("after"))
        assertEquals("#ffffff", result.getString("svgFill"))
        assertEquals("#000000", result.getString("svgText"))
    }

    @Test fun nightClearsAuthorCardsButKeepsSvgIllustrations() = withPage { view ->
        evaluate(view, EpubThemeOverrides.script(ReaderSettings(nightMode = true)))
        val result = styles(view)
        assertEquals("rgba(0, 0, 0, 0)", result.getString("cardBackground"))
        assertEquals("none", result.getString("gradient"))
        assertEquals("rgba(0, 0, 0, 0)", result.getString("cellBackground"))
        assertEquals("rgb(176, 176, 176)", result.getString("cardColor"))
        assertEquals(18.0 * 9 / 16, result.getString("cardSize").removeSuffix("px").toDouble(), .01)
        assertEquals("rgba(0, 0, 0, 0)", result.getString("saturated"))
        assertEquals("#ffffff", result.getString("svgFill"))
    }

    @Test fun switchingBackToDayStillUsesAppStyleOverAuthorInlineValues() = withPage { view ->
        evaluate(view, EpubThemeOverrides.script(ReaderSettings(nightMode = true)))
        evaluate(view, EpubThemeOverrides.script(ReaderSettings()))
        val result = styles(view)
        assertEquals("rgba(0, 0, 0, 0)", result.getString("cardBackground"))
        assertEquals("rgb(51, 51, 51)", result.getString("cardColor"))
        assertEquals(18.0 * 9 / 16, result.getString("cardSize").removeSuffix("px").toDouble(), .01)
        assertEquals("important", result.getString("priority"))
        assertEquals("0px", result.getString("before"))
    }

    @Test fun repeatedPageNotificationsReuseTheSameAppliedStateInsteadOfScanningAgain() = withPage { view ->
        val script = EpubThemeOverrides.script(ReaderSettings(nightMode = true))
        evaluate(view, script)
        evaluate(view, "window.savedRecords=window.__shenReaderTheme.records;true")
        evaluate(view, script)
        assertEquals("true", evaluate(view, "window.savedRecords===window.__shenReaderTheme.records"))
    }

    @Test fun nativePaperKeepsDocumentTransparentAndSwitchingBackRestoresCssBackground() = withPage { view ->
        val settings = ReaderSettings(background = ReaderBackgroundPresets.xuan)
        evaluate(view, EpubThemeOverrides.script(settings, nativeBackground = true))
        assertEquals(
            "\"rgba(0, 0, 0, 0)\"",
            evaluate(view, "getComputedStyle(document.documentElement).backgroundColor"),
        )
        assertEquals("\"rgba(0, 0, 0, 0)\"", evaluate(view, "getComputedStyle(document.body).backgroundColor"))
        evaluate(view, EpubThemeOverrides.script(settings))
        assertEquals(
            "\"rgb(247, 246, 241)\"",
            evaluate(view, "getComputedStyle(document.documentElement).backgroundColor"),
        )
    }

    @Test fun scaledTextAndEmParagraphSpacingUseOneFontConversion() = withPage { view ->
        evaluate(
            view,
            EpubThemeOverrides.script(ReaderSettings(textSizeSp = 20f, paragraphSpacingEm = 1.5f), textScale = 1.5f),
        )
        val result = styles(view)
        assertEquals(30.0 * 9 / 16, result.getString("cardSize").removeSuffix("px").toDouble(), .01)
        assertEquals("45px", result.getString("after"))
        assertEquals("60px", result.getString("indent"))
    }

    @Test fun dialogueScalesWithProseWithoutFlatteningItsHierarchy() = withPage { view ->
        for (size in listOf(12f, 22f, 32f)) {
            evaluate(view, EpubThemeOverrides.script(ReaderSettings(textSizeSp = size)))
            val large = evaluate(view, "parseFloat(getComputedStyle(large).fontSize)").toDouble()
            val small = evaluate(view, "parseFloat(getComputedStyle(smallDialogue).fontSize)").toDouble()
            assertEquals(size * 1.6, large, .02)
            assertEquals(size * .7, small, .02)
        }
    }

    @Test fun centeredIllustrationsAndLocalFontsKeepAuthorIntent() = withPage { view ->
        evaluate(view, EpubThemeOverrides.script(ReaderSettings(fontId = "serif")))
        assertEquals("\"center\"", evaluate(view, "getComputedStyle(illustration).textAlign"))
        assertEquals("\"0px\"", evaluate(view, "getComputedStyle(illustration).textIndent"))
        assertEquals("\"monospace\"", evaluate(view, "getComputedStyle(localFont).fontFamily"))
        assertEquals("\"rgb(180, 0, 0)\"", evaluate(view, "getComputedStyle(large).color"))
    }

    @Test fun nightMakesAccentReadableWithoutReplacingItWithTheBodyColor() = withPage { view ->
        evaluate(view, EpubThemeOverrides.script(ReaderSettings(nightMode = true)))
        assertEquals(
            "true",
            evaluate(
                view,
                """
            (function(){var c=getComputedStyle(large).color.match(/[\d.]+/g).slice(0,3).map(Number);
              function l(v){var x=v.map(function(n){n/=255;return n<=.04045?n/12.92:Math.pow((n+.055)/1.055,2.4);});
                return x[0]*.2126+x[1]*.7152+x[2]*.0722;}
              var bg=l([26,26,26]);return c[0]>c[1]&&(l(c)+.05)/(bg+.05)>=4.5;
            })()
                """.trimIndent(),
            ),
        )
        evaluate(view, EpubThemeOverrides.script(ReaderSettings()))
        assertEquals("\"rgb(180, 0, 0)\"", evaluate(view, "getComputedStyle(large).color"))
    }

    private fun withPage(action: suspend (WebView) -> Unit) = runBlocking {
        withTimeout(20_000) {
            withContext(Dispatchers.Main) {
                val view = WebView(ApplicationProvider.getApplicationContext<Context>())
                val loaded = CompletableDeferred<Unit>()
                try {
                    view.settings.javaScriptEnabled = true
                    view.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            loaded.complete(Unit)
                        }
                    }
                    view.loadDataWithBaseURL("https://reader.test/chapter.xhtml", HTML, "text/html", "UTF-8", null)
                    loaded.await()
                    action(view)
                } finally {
                    view.destroy()
                }
            }
        }
    }

    private suspend fun evaluate(view: WebView, script: String): String = suspendCancellableCoroutine { pending ->
        view.evaluateJavascript(script) { if (pending.isActive) pending.resume(it ?: "null") }
    }

    private suspend fun styles(view: WebView): JSONObject {
        val result =
            evaluate(
                view,
                """
            JSON.stringify({cardBackground:getComputedStyle(card).backgroundColor,cardColor:getComputedStyle(card).color,
              gradient:getComputedStyle(gradient).backgroundImage,cardSize:getComputedStyle(card).fontSize,cellBackground:getComputedStyle(cell).backgroundColor,
              saturated:getComputedStyle(saturated).backgroundColor,indent:getComputedStyle(paragraph).textIndent,
              before:getComputedStyle(paragraph).marginTop,after:getComputedStyle(paragraph).marginBottom,
              priority:card.style.getPropertyPriority('background-color'),svgFill:shape.getAttribute('fill'),
              svgText:svgText.getAttribute('fill')})
                """.trimIndent(),
            )
        return JSONObject(JSONObject("{\"result\":$result}").getString("result"))
    }

    private companion object {
        val HTML = """
            <html><head><meta name="viewport" content="width=device-width, initial-scale=1"/>
            <style>html{background:#1a1a1a}td{background:#faf8f4!important;color:#111!important}</style></head>
            <body style="background:#fff!important;color:#111!important">
              <aside id="card" style="background-color:#fff!important;color:#000!important;font-size:9px!important">提示框</aside>
              <div id="gradient" style="background-image:linear-gradient(#fff,#faf8f4)">浅色渐变</div>
              <table><tr><td id="cell">表格单元格</td></tr></table>
              <p id="paragraph" style="margin-top:27px!important;margin-bottom:31px!important;text-indent:8em!important">正文</p>
              <p><span id="large" style="font-size:1.6em;color:#b40000">大声的对白</span>
                <span id="smallDialogue" style="font-size:.7em">小声的对白</span></p>
              <p id="illustration" style="text-align:center;text-indent:0"><svg width="40" height="30"><rect width="40" height="30"/></svg></p>
              <p><span id="localFont" style="font-family:monospace">局部字形</span></p>
              <div id="saturated" style="background:#ba401e;color:#fff">语义强调</div>
              <svg><rect id="shape" fill="#ffffff"/><text id="svgText" fill="#000000">图中文字</text></svg>
            </body></html>
        """.trimIndent()
    }
}
