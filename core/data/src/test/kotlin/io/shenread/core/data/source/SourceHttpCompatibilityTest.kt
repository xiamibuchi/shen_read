package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.url.HttpMethod
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class SourceHttpCompatibilityTest {
    @Test fun explicitDnsPostAndRedirectPolicyUseTheActualHttpRequest() = runBlocking {
        Fixture().use { server ->
            val host = OkHttpHostServices(3)
            val base = server.url.replace("127.0.0.1", "books.invalid")
            val response = host.fetch(
                RequestSpec(
                    base + "/post",
                    method = HttpMethod.POST,
                    body = "key=value",
                    dnsIp = "127.0.0.1",
                    headers = mapOf("X-Test" to "present"),
                ),
            )
            assertThat(response.body).isEqualTo("ok")
            assertThat(server.requests.first()).contains("POST /post ")
            assertThat(server.requests.first()).contains("key=value")
            val noFollow = host.fetch(RequestSpec(base + "/redirect", dnsIp = "127.0.0.1", followRedirects = false))
            assertThat(noFollow.statusCode).isEqualTo(302)
            val followed = host.fetch(RequestSpec(base + "/redirect", dnsIp = "127.0.0.1"))
            assertThat(followed.finalUrl).isEqualTo(base + "/final")
            assertThat(followed.body).isEqualTo("ok")
        }
    }

    @Test
    fun crossHostRedirectDropsExplicitCredentialsAndRechecksDns() = runBlocking {
        Fixture().use { server ->
            val result = OkHttpHostServices(3).fetch(
                RequestSpec(
                    server.url + "/cross",
                    headers = mapOf("Authorization" to "secret-fixture", "Cookie" to "fixture=value"),
                ),
            )
            assertThat(result.body).isEqualTo("ok")
            assertThat(server.requests.last()).contains("Host: localhost")
            assertThat(server.requests.last()).doesNotContain("secret-fixture")
            assertThat(server.requests.last()).doesNotContain("fixture=value")
        }
    }
    private class Fixture : java.io.Closeable {
        private val server = ServerSocket(0)
        val url = "http://127.0.0.1:${server.localPort}"
        val requests = CopyOnWriteArrayList<String>()
        private val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    it.soTimeout = 5000
                    val reader = it.getInputStream().bufferedReader()
                    val lines = generateSequence { reader.readLine() }.takeWhile(String::isNotEmpty).toList()
                    val length = lines.firstOrNull { line -> line.startsWith("Content-Length:", true) }
                        ?.substringAfter(':')?.trim()?.toInt() ?: 0
                    val body = CharArray(length)
                    var count = 0
                    while (count <
                        length
                    ) {
                        val read = reader.read(body, count, length - count)
                        if (read <
                            0
                        ) {
                            break
                        }
                        count += read
                    }
                    requests += lines.joinToString("\n") + "\n" + String(body)
                    val redirect = lines.first().contains(" /redirect ") || lines.first().contains(" /cross ")
                    val location = if (lines.first().contains(" /cross ")) {
                        url.replace("127.0.0.1", "localhost") +
                            "/final"
                    } else {
                        "/final"
                    }
                    val status = if (redirect) "302 Found\r\nLocation: $location" else "200 OK"

                    // Keep the HTTP framing bytes explicit.
                    @Suppress("StringShouldBeRawString")
                    val wire = "HTTP/1.1 $status\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                    it.getOutputStream().write(wire.toByteArray())
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(1000)
        }
    }
}
