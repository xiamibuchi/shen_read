package io.shenread.core.data.source

import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class HostCancellationTest {
    @Test fun hangingRequestCanBeCancelledBeforeDefaultNetworkTimeout() = checkCancellation(bytes = false)

    @Test fun hangingImageRequestCanBeCancelledBeforeDefaultNetworkTimeout() = checkCancellation(bytes = true)

    private fun checkCancellation(bytes: Boolean) = runBlocking {
        ServerSocket(0).use { server ->
            val worker = kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    server.accept().use { socket ->
                        socket.getInputStream().use { input ->
                            while (input.read() !=
                                -1
                            ) { /* wait for cancellation */ }
                        }
                    }
                }
            }
            val started = System.nanoTime()
            val result = runCatching {
                withTimeout(CANCEL_AFTER_MS) {
                    val host = OkHttpHostServices(NETWORK_TIMEOUT_SECONDS)
                    val request = RequestSpec("http://127.0.0.1:${server.localPort}/")
                    if (bytes) host.fetchBytes(request) else host.fetch(request)
                }
            }
            assertTrue(result.exceptionOrNull() is TimeoutCancellationException)
            assertTrue((System.nanoTime() - started) / NANOS_PER_MS < MAX_ELAPSED_MS)
            worker.join(WORKER_JOIN_MS)
        }
    }

    private companion object {
        const val CANCEL_AFTER_MS = 300L
        const val NETWORK_TIMEOUT_SECONDS = 20L
        const val MAX_ELAPSED_MS = 3000L
        const val WORKER_JOIN_MS = 500L
        const val NANOS_PER_MS = 1_000_000L
    }
}
