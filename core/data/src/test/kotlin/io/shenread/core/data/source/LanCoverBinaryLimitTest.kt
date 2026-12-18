@file:Suppress("MagicNumber")

package io.shenread.core.data.source

import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Actual loopback HTTP streams: failures cannot pass by buffering the complete response first. */
class LanCoverBinaryLimitTest {
    @Test fun oversizedDeclaredLengthIsRejectedBeforeAnyResponseBodyArrives() = runBlocking {
        val closed = CountDownLatch(1)
        LocalResponse { socket ->
            writeHeaders(socket, "Content-Length: ${LIMIT + 1}")
            // Intentionally never send a body. Reading before checking length would time out instead.
            observeDisconnect(socket, closed)
        }.use { server ->
            val failure = runCatching { fetch(server.port) }.exceptionOrNull()
            assertTrue(
                "Declared oversize must fail before trying to read the body",
                failure is IllegalArgumentException,
            )
            assertTrue(failure?.message.orEmpty().contains("图片超过大小限制"))
            assertTrue("Rejected response must release its socket", closed.await(1500, TimeUnit.MILLISECONDS))
            server.assertHealthy()
        }
    }

    @Test fun chunkedResponseIsRejectedAsSoonAsAccumulatedBytesExceedTheLimit() = runBlocking {
        val closed = CountDownLatch(1)
        LocalResponse { socket ->
            writeHeaders(socket, "Transfer-Encoding: chunked")
            writeChunk(socket, ByteArray(LIMIT / 2) { 7 })
            writeChunk(socket, ByteArray(LIMIT) { 11 })
            // No terminating chunk: a full-body buffering implementation would hang until timeout.
            observeDisconnect(socket, closed)
        }.use { server ->
            val failure = runCatching { fetch(server.port) }.exceptionOrNull()
            assertTrue("Unbounded chunked body must fail during streaming", failure is IllegalArgumentException)
            assertTrue(failure?.message.orEmpty().contains("图片超过大小限制"))
            assertTrue("Limit rejection must close the in-flight stream", closed.await(1500, TimeUnit.MILLISECONDS))
            server.assertHealthy()
        }
    }

    @Test fun exactLimitBytesRemainCompleteForFixedLengthAndChunkedResponses() = runBlocking {
        val expected = ByteArray(LIMIT) { (it % 251).toByte() }
        for (chunked in listOf(false, true)) {
            LocalResponse { socket ->
                if (chunked) {
                    writeHeaders(socket, "Transfer-Encoding: chunked")
                    writeChunk(socket, expected.copyOfRange(0, 17))
                    writeChunk(socket, expected.copyOfRange(17, 328))
                    writeChunk(socket, expected.copyOfRange(328, expected.size))
                    socket.getOutputStream().apply {
                        write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        flush()
                    }
                } else {
                    writeHeaders(socket, "Content-Length: ${expected.size}")
                    socket.getOutputStream().apply {
                        write(expected)
                        flush()
                    }
                }
            }.use { server ->
                assertArrayEquals(
                    "All binary bytes, including zeros, must survive unchanged",
                    expected,
                    fetch(server.port),
                )
                server.assertHealthy()
            }
        }
    }

    @Test fun cancellingAnAlreadyStreamingBinaryResponseClosesTheSocketWithoutWaitingForNetworkTimeout() = runBlocking {
        val bodyStarted = CountDownLatch(1)
        val closed = CountDownLatch(1)
        LocalResponse { socket ->
            writeHeaders(socket, "Transfer-Encoding: chunked")
            writeChunk(socket, ByteArray(64) { 9 })
            bodyStarted.countDown()
            observeDisconnect(socket, closed)
        }.use { server ->
            val download = async(Dispatchers.IO) { fetch(server.port) }
            try {
                val started = withContext(Dispatchers.IO) { bodyStarted.await(2000, TimeUnit.MILLISECONDS) }
                assertTrue("The test must cancel after the response body has started", started)
                withTimeout(1000) { download.cancelAndJoin() }
                assertTrue(download.isCancelled)
                assertTrue("Cancellation must close the active HTTP body", closed.await(1500, TimeUnit.MILLISECONDS))
                server.assertHealthy()
            } finally {
                download.cancelAndJoin()
            }
        }
    }

    private suspend fun fetch(port: Int): ByteArray? = OkHttpHostServices(2)
        .fetchBytes(RequestSpec("http://127.0.0.1:$port/cover"), LIMIT)

    private class LocalResponse(respond: (Socket) -> Unit) : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        private val accepted = AtomicReference<Socket?>()
        private val failure = AtomicReference<Throwable?>()
        val port: Int get() = server.localPort
        private val worker = thread(name = "lan-cover-limit-loopback", isDaemon = true) {
            try {
                server.accept().use { socket ->
                    accepted.set(socket)
                    socket.soTimeout = 3000
                    val input = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while (!input.readLine().isNullOrEmpty()) { /* drain only the GET request headers */ }
                    respond(socket)
                }
            } catch (error: Exception) {
                if (!server.isClosed) failure.set(error)
            }
        }
        fun assertHealthy() {
            worker.join(1000)
            assertTrue("Local HTTP response worker must finish", !worker.isAlive)
            assertNull("Local HTTP fixture failed", failure.get())
        }
        override fun close() {
            server.close()
            accepted.get()?.close()
            worker.join(1000)
        }
    }

    private companion object {
        const val LIMIT = 1024

        // This fixture distinguishes carriage returns and line feeds explicitly.
        @Suppress("StringShouldBeRawString")
        fun writeHeaders(socket: Socket, bodyHeader: String) {
            val header = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n$bodyHeader\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(header.toByteArray(Charsets.US_ASCII))
                flush()
            }
        }
        fun writeChunk(socket: Socket, bytes: ByteArray) {
            socket.getOutputStream().apply {
                write((bytes.size.toString(16) + "\r\n").toByteArray(Charsets.US_ASCII))
                write(bytes)
                write("\r\n".toByteArray(Charsets.US_ASCII))
                flush()
            }
        }
        fun observeDisconnect(socket: Socket, closed: CountDownLatch) {
            try {
                if (socket.getInputStream().read() == -1) closed.countDown()
            } catch (error: SocketTimeoutException) {
                throw error
            } catch (_: SocketException) {
                closed.countDown()
            }
        }
    }
}
