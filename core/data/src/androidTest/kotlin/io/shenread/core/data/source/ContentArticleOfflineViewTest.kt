package io.shenread.core.data.source

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.model.source.ContentSource
import io.shenread.core.model.source.SubscriptionArticle
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContentArticleOfflineViewTest {
    @Test fun unavailableRemoteLibraryDoesNotReplaceCachedBodyWithAnErrorPage() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val parser = ContentSourceParser(object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec) = throw java.io.IOException("离线")
        })
        val source =
            ContentSource(
                "https://offline-view.test",
                "离线资讯",
                """{
            "jsLib":"{\"lib\":\"https://offline-view.test/script.js\"}"
        }""",
            )
        val article = SubscriptionArticle(
            "offline",
            source.sourceUrl,
            "离线文章",
            source.sourceUrl,
            content = "<article>缓存正文</article>",
        )
        val view = withContext(Dispatchers.Main) {
            ContentArticleWebViews(OkHttpHostServices(1), parser)
                .create(context, article, source)
        }
        try {
            val text = java.util.concurrent.atomic.AtomicReference("")
            withTimeout(5000) {
                while (!text.get().contains("缓存正文")) {
                    withContext(Dispatchers.Main) {
                        view.evaluateJavascript("document.body.innerText") { text.set(it) }
                    }
                    delay(20)
                }
            }
            assertTrue(text.get().contains("部分资源或脚本不可用"))
        } finally {
            withContext(Dispatchers.Main) { view.destroy() }
        }
    }
}
