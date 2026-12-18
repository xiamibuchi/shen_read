package io.shenread.core.data.download

import com.google.common.truth.Truth.assertThat
import io.shenread.core.contracts.source.TransientNetworkException
import io.shenread.core.database.entity.DownloadTaskEntity
import kotlinx.coroutines.*
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

class DirectFileDownloaderTest {
    private val downloader = DirectFileDownloader()

    @Test fun resumesOnlyTheMissingRange() = runBlocking {
        RangeServer { "206 Partial Content" to "def" }.use { server ->
            withPartial { file ->
                val checkpoints = mutableListOf<FileCheckpoint>()
                downloader.download(task(server.url), emptyMap(), file, checkpoints::add)
                assertThat(file.readText()).isEqualTo("abcdef")
                assertThat(server.requests.single()["range"]).isEqualTo("bytes=3-")
                assertThat(server.requests.single()["if-range"]).isEqualTo("\"v1\"")
                assertThat(checkpoints.last().bytes).isEqualTo(6)
            }
        }
    }

    @Test fun ignoringRangeTruncatesInsteadOfAppendingAnEntireFile() = runBlocking {
        RangeServer { "200 OK" to "abcdef" }.use { server ->
            withPartial { file ->
                downloader.download(task(server.url), emptyMap(), file) {}
                assertThat(file.readText()).isEqualTo("abcdef")
            }
        }
    }

    @Test fun missingValidatorRestartsSafely() = runBlocking {
        RangeServer { "200 OK" to "abcdef" }.use { server ->
            withPartial { file ->
                downloader.download(task(server.url).copy(etag = null), emptyMap(), file) {}
                assertThat(server.requests.single()).doesNotContainKey("range")
                assertThat(file.readText()).isEqualTo("abcdef")
            }
        }
    }

    @Test fun rejectsWrongRangeAndPreservesExistingContent() = runBlocking {
        RangeServer(contentRange = "bytes 2-5/6") { "206 Partial Content" to "cdef" }.use { server ->
            withPartial { file ->
                val failure = runCatching {
                    downloader.download(task(server.url), emptyMap(), file) {}
                }.exceptionOrNull()
                assertThat(failure).isInstanceOf(IllegalStateException::class.java)
                assertThat(file.readText()).isEqualTo("abc")
            }
        }
    }

    @Test fun completePartialCanFinishOn416ButOnlyWithMatchingValidator() = runBlocking {
        RangeServer(contentRange = "bytes */3") { "416 Range Not Satisfiable" to "" }.use { server ->
            withPartial { file ->
                downloader.download(task(server.url), emptyMap(), file) {}
                val error = runCatching {
                    downloader.download(task(server.url).copy(etag = "other"), emptyMap(), file) {}
                }
                assertThat(error.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
            }
        }
    }

    @Test fun preservesPartialBytesWhenTheConnectionEndsEarlyAndThenResumes() = runBlocking {
        var attempt = 0
        RangeServer { if (attempt++ == 0) "200 OK" to "abc" else "206 Partial Content" to "def" }
            .use { server ->
                withPartial("") { file ->
                    var checkpoint: FileCheckpoint? = null
                    val error = runCatching {
                        downloader.download(task(server.url), emptyMap(), file) { checkpoint = it }
                    }
                    assertThat(error.exceptionOrNull()).isInstanceOf(TransientNetworkException::class.java)
                    assertThat(file.readText()).isEqualTo("abc")
                    downloader.download(task(server.url).copy(etag = checkpoint?.etag), emptyMap(), file) {}
                    assertThat(file.readText()).isEqualTo("abcdef")
                    assertThat(server.requests.last()["range"]).isEqualTo("bytes=3-")
                }
            }
    }

    @Test fun retryBudgetNeverResetsForNetworkFailuresOrLongServerCooldowns() {
        val error = TransientNetworkException("offline")
        assertThat(
            (0..4).map {
                assetRetryDelay(it, error) != null
            },
        ).containsExactly(true, true, true, false, false).inOrder()
        assertThat(assetRetryDelay(0, TransientNetworkException("limited", 60_000))).isNull()
        assertThat(assetRetryDelay(0, java.io.IOException("disk full"))).isNull()
        assertThat(assetRetryDelay(0, javax.net.ssl.SSLException("certificate"))).isNull()
    }

    @Test fun protocolBoundsAlsoApplyWhenACompletedPartialReceives416() = runBlocking {
        RangeServer(contentRange = "bytes */3") { "416 Range Not Satisfiable" to "" }.use { server ->
            withPartial { file ->
                for (options in listOf(FileTransferOptions(maxBytes = 2), FileTransferOptions(expectedSize = 4))) {
                    val error = runCatching {
                        downloader.download(task(server.url), emptyMap(), file, options) {}
                    }.exceptionOrNull()
                    assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
                    assertThat(file.readText()).isEqualTo("abc")
                }
            }
        }
    }

    @Test fun protocolAdapterUsesTheSameCheckpointsWithoutChangingItsClientHeaders() = runBlocking {
        RangeServer { "206 Partial Content" to "def" }.use { server ->
            withPartial { file ->
                val checkpoints = mutableListOf<FileCheckpoint>()
                val client = okhttp3.OkHttpClient()
                val options = FileTransferOptions(
                    execute = { request ->
                        client.newCall(request.newBuilder().header("Authorization", "NAS").build()).execute()
                    },
                    expectedSize = 6,
                    inspect = { assertThat(it.code).isEqualTo(206) },
                )
                downloader.download(task(server.url), emptyMap(), file, options, checkpoints::add)
                assertThat(server.requests.single()["authorization"]).isEqualTo("NAS")
                assertThat(server.requests.single()["range"]).isEqualTo("bytes=3-")
                assertThat(checkpoints.last().bytes).isEqualTo(6)
                assertThat(file.readText()).isEqualTo("abcdef")
            }
        }
    }

    private fun task(url: String) = DownloadTaskEntity(
        identity = "test",
        bookId = "book",
        chapterIndex = 0,
        title = "fixture",
        url = url,
        fileName = "test.bin",
        etag = "\"v1\"",
    )

    private suspend fun withPartial(initial: String = "abc", block: suspend (File) -> Unit) {
        val directory = kotlin.io.path.createTempDirectory("resume-test").toFile()
        try {
            block(File(directory, "part").apply { writeText(initial) })
        } finally {
            directory.deleteRecursively()
        }
    }

    private class RangeServer(val contentRange: String = "bytes 3-5/6", val response: () -> Pair<String, String>) :
        Closeable {
        private val server = ServerSocket(0)
        val url = "http://127.0.0.1:" + server.localPort + "/file"
        val requests = CopyOnWriteArrayList<Map<String, String>>()
        private val thread = kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        reader.readLine()
                        val headers = mutableMapOf<String, String>()
                        while (true) {
                            val line = reader.readLine()?.takeIf { it.isNotEmpty() } ?: break
                            headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
                        }
                        requests.add(headers)
                        val (status, body) = response()
                        val length = if (status.startsWith("200")) 6 else body.length

                        // Keep the HTTP framing bytes explicit.
                        @Suppress("StringShouldBeRawString")
                        val head = "HTTP/1.1 $status\r\nContent-Length: $length\r\nETag: \"v1\"\r\n" +
                            "Content-Range: $contentRange\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write((head + body).toByteArray())
                    }
                }
            }
        }
        override fun close() {
            server.close()
            thread.join(1000)
        }
    }
}
