package io.shenread.core.data.source

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class WebContentLoaderTest {
    @Test
    fun mediaRulesWaitForAnAudioElementInsertedAfterPageFinished() = runBlocking {
        BrowserFixture().use { server ->
            val context = ApplicationProvider.getApplicationContext<android.content.Context>()
            val loader = WebContentLoader(context)
            var captured: io.shenread.engine.url.HttpResult? = null
            val network = OkHttpHostServices(10L, WebViewRunner(context, loader), webContent = loader)
            val host = object : io.shenread.engine.js.HostServices by network {
                override suspend fun fetchWebContent(spec: RequestSpec, script: String?, sourceRegex: String?) =
                    network.fetchWebContent(spec, script, sourceRegex).also { captured = it }
            }
            val parser = RuleSourceParser(host)
            val source = io.shenread.core.model.source.BookSource(
                server.url,
                "异步音频",
                type = 1,
                ruleContent = io.shenread.core.model.source.BookSource.ContentRule(content = "audio@src"),
            )
            val body = parser.contentBody(source, server.url + "/delayed-audio,{\"webView\":true}")
            val selected = io.shenread.engine.SourceEngine().setContent(captured?.body).getString("audio@src")
            assertEquals(
                "final=${captured?.finalUrl}, selected=$selected",
                server.url + "/episode.mp3",
                (body as? io.shenread.core.model.book.ChapterBody.Media)?.url,
            )
        }
    }

    @Test
    fun cancellingAnUnfinishedPageDoesNotCopyItsWebViewCookiesBack() = runBlocking {
        BrowserFixture().use { server ->
            val tag = "web-content-cancelled"
            val loader = WebContentLoader(ApplicationProvider.getApplicationContext())
            CookieStore.clear(tag)
            val loading = async(Dispatchers.Default) {
                loader.fetch(RequestSpec(server.url + "/cancel", cookieTag = tag), null, "/never-matches")
            }
            try {
                withTimeout(5000) {
                    while (!withContext(Dispatchers.Main) {
                            android.webkit.CookieManager.getInstance().getCookie(server.url).orEmpty()
                        }.contains(server.cancellationCookie)
                    ) {
                        delay(10)
                    }
                }
                loading.cancelAndJoin()
                assertEquals("", CookieStore.cookieHeader(tag, server.url + "/"))
            } finally {
                loading.cancelAndJoin()
                CookieStore.clear(tag)
            }
        }
    }

    @Test
    fun postHeadAndCustomDnsRequestsRenderWithoutPreflightRejection() = runBlocking {
        BrowserFixture().use { server ->
            val loader = WebContentLoader(ApplicationProvider.getApplicationContext())
            val base = server.url.replace("127.0.0.1", "books.invalid")
            val post = loader.fetch(
                RequestSpec(
                    base + "/post",
                    method = io.shenread.engine.url.HttpMethod.POST,
                    body = "key=value",
                    dnsIp = "127.0.0.1",
                    followRedirects = false,
                ),
                "document.getElementById('value').textContent",
                null,
            )
            assertTrue(post.error.orEmpty(), post.isSuccessful)
            assertEquals("script-rendered", post.body)
            assertTrue(server.requests.any { it.startsWith("POST /post ") })
            val head = loader.fetch(
                RequestSpec(
                    base + "/head",
                    method = io.shenread.engine.url.HttpMethod.HEAD,
                    dnsOverrides = mapOf("books.invalid" to listOf("127.0.0.1")),
                ),
                "document.title",
                null,
            )
            assertTrue(head.error.orEmpty(), head.isSuccessful)
            assertTrue(server.requests.any { it.startsWith("HEAD /head ") })
            val sniffed = loader.fetch(RequestSpec(base + "/media", dnsIp = "127.0.0.1"), null, ".*/asset\\.png")
            assertTrue(sniffed.error.orEmpty(), sniffed.isSuccessful)
            assertEquals(base + "/asset.png", sniffed.body)
        }
    }

    @Test
    fun renderedPageAndResourceInterceptionUseRealWebViewRequests() = runBlocking {
        BrowserFixture().use { server ->
            val loader = WebContentLoader(ApplicationProvider.getApplicationContext())
            val tag = "web-content-first-request"
            val expectedCookie = "source_first_request=" + java.util.UUID.randomUUID().toString()
            CookieStore.setCookieHeader(tag, server.url + "/", expectedCookie)
            try {
                val rendered = loader.fetch(
                    RequestSpec(
                        server.url + "/rendered",
                        headers = mapOf("X-Source-Test" to "present"),
                        cookieTag = tag,
                    ),
                    "document.getElementById('value').textContent",
                    null,
                )
                assertTrue(rendered.error.orEmpty(), rendered.isSuccessful)
                assertEquals("script-rendered", rendered.body)
                val first = server.requests.first()
                assertTrue(first.contains("X-Source-Test: present", true))
                assertTrue("First request must use the source's cookie", first.contains(expectedCookie))
                val intercepted = loader.fetch(RequestSpec(server.url + "/media"), null, ".*/asset\\.png")
                assertTrue(intercepted.error.orEmpty() + server.requests.joinToString("\n"), intercepted.isSuccessful)
                assertEquals(server.url + "/asset.png", intercepted.body)
            } finally {
                CookieStore.clear(tag)
            }
        }
    }

    private class BrowserFixture : java.io.Closeable {
        private val server = ServerSocket(0)
        val requests = CopyOnWriteArrayList<String>()
        val url = "http://127.0.0.1:${server.localPort}"
        val cancellationCookie = "cancelled_view=" + java.util.UUID.randomUUID().toString()
        private val worker = thread(name = "source-web-fixture", isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use {
                        it.soTimeout = 5000
                        val reader = it.getInputStream().bufferedReader()
                        val header = generateSequence { reader.readLine() }
                            .takeWhile(String::isNotEmpty).joinToString("\n")
                        val length = Regex("(?im)^content-length: ([0-9]+)")
                            .find(header)?.groupValues?.get(1)?.toInt() ?: 0
                        repeat(length) { reader.read() }
                        requests += header
                        val body = when {
                            header.startsWith("GET /delayed-audio ") ->
                                "<html><body><audio src='about:blank'></audio><script>setTimeout(function(){" +
                                    "document.querySelector('audio').src='/episode.mp3'},700)</script></body></html>"

                            header.startsWith("GET /cancel ") ->
                                "<html><body><script>document.cookie='$cancellationCookie;path=/';</script></body></html>"

                            header.startsWith("GET /media ") -> "<html><body><img src='/asset.png'></body></html>"

                            else ->
                                "<html><body><div id='value'>before</div><script>" +
                                    "document.getElementById('value').textContent='script-rendered';</script></body></html>"
                        }.toByteArray()
                        runCatching {
                            val output = it.getOutputStream()
                            output.write(
                                (
                                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=UTF-8\r\n" +
                                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                    ).toByteArray(),
                            )
                            output.write(body)
                            output.flush()
                        }
                    }
                }.getOrElse { failure ->
                    // Chromium can open a speculative socket and close it without an HTTP request.
                    if (failure !is java.io.IOException) throw failure
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(5000)
        }
    }
}
