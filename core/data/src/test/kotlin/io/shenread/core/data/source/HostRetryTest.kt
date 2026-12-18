package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.net.ServerSocket

class HostRetryTest {
    // This fixture distinguishes carriage returns and line feeds explicitly.
    @Suppress("StringShouldBeRawString")
    @Test
    fun imageHttpFailuresKeepStatusAndRetryHintsInsteadOfBecomingRuleErrors() = runBlocking {
        ServerSocket(0).use { server ->
            val thread = kotlin.concurrent.thread(isDaemon = true) {
                for (index in 0..1) {
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) { /* request headers */ }
                        val response = if (index == 0) {
                            "HTTP/1.1 503 Service Unavailable\r\nRetry-After: 2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        } else {
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                        }
                        socket.getOutputStream().write(response.toByteArray())
                    }
                }
            }
            val request = RequestSpec("http://127.0.0.1:${server.localPort}/image")
            val host = OkHttpHostServices(5)
            try {
                host.fetchBytes(request)
                org.junit.Assert.fail("expected transient HTTP failure")
            } catch (error: TransientNetworkException) {
                assertThat(error.retryAfterMillis).isEqualTo(2000)
            }
            assertThat(host.fetchBytes(request)?.decodeToString()).isEqualTo("ok")
            thread.join(1000)
        }
    }
}
