package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class SourceDownloadLimitTest {
    @Test
    fun inlineResponsesUseDecodedByteLengthsForTheSameLimit() = runBlocking {
        val host = OkHttpHostServices(5)
        val spec = RequestSpec("data:;base64,5LiJ")
        assertThrows(SourceResponseTooLargeException::class.java) {
            runBlocking { host.fetchBounded(spec, 2) }
        }
        assertThat(host.fetchBounded(spec, 3).body).isEqualTo("三")
    }

    @Test
    fun streamingResponseWithoutAContentLengthCannotExceedTheSourceLimit() {
        ResponseFixture("x".repeat(100).toByteArray()).use { fixture ->
            assertThrows(SourceResponseTooLargeException::class.java) {
                runBlocking { OkHttpHostServices(5).fetchBounded(RequestSpec(fixture.url), 10) }
            }
        }
    }

    @Test
    fun remoteSourceDownloadAcceptsTenMiB() = runBlocking {
        val limit = 10 * 1024 * 1024
        ResponseFixture(ByteArray(limit) { 'x'.code.toByte() }).use { fixture ->
            val fetcher = OkHttpRemoteSourceFetcher(OkHttpHostServices(5))
            assertThat(fetcher.fetch(fixture.url)?.length).isEqualTo(limit)
        }
    }

    @Test
    fun remoteSourceDownloadRejectsOneByteOverTenMiB() {
        ResponseFixture(ByteArray(10 * 1024 * 1024 + 1) { 'x'.code.toByte() }).use { fixture ->
            val fetcher = OkHttpRemoteSourceFetcher(OkHttpHostServices(5))
            val error = assertThrows(SourceResponseTooLargeException::class.java) {
                runBlocking { fetcher.fetch(fixture.url) }
            }
            assertThat(error.message).contains("10 MiB")
        }
    }

    @Test
    fun boundedResponsesStillDecodeUtf8BomAndChineseNames() = runBlocking {
        val json = """{"bookSourceName":"中文书源"}"""
        ResponseFixture(byteArrayOf(-17, -69, -65) + json.toByteArray()).use { fixture ->
            val result = OkHttpHostServices(5).fetchBounded(RequestSpec(fixture.url), 1000)
            assertThat(result.body).isEqualTo(json)
        }
    }

    private class ResponseFixture(private val body: ByteArray) : java.io.Closeable {
        private val server = ServerSocket(0)
        val url = "http://127.0.0.1:${server.localPort}/sources.json"
        private val worker = thread(name = "bounded-source-response", isDaemon = true) {
            val client = runCatching { server.accept() }.getOrNull()
            client?.use { socket ->
                socket.soTimeout = 5000
                val reader = socket.getInputStream().bufferedReader()
                generateSequence { reader.readLine() }.takeWhile(String::isNotEmpty).forEach { /* Consume request. */ }
                runCatching {
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=UTF-8\r\n".toByteArray())
                        write("Connection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }
        override fun close() {
            server.close()
            worker.join(5000)
        }
    }
}
