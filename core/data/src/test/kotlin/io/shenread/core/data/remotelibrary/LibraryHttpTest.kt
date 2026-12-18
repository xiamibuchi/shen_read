package io.shenread.core.data.remotelibrary

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.shenread.core.model.book.LibraryEntry
import io.shenread.core.model.book.LibraryServer
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

class LibraryHttpTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `readonly NAS authenticates and browses without creating a directory`(): Unit = runBlocking {
        Fixture { exchange, root ->
            if (exchange.requestHeaders.getFirst("Authorization") != Credentials.basic("reader", "secret")) {
                exchange.responseHeaders.add("WWW-Authenticate", "Basic realm=\"nas\"")
                exchange.reply(401)
            } else {
                exchange.reply(207, wrap(entry(root + "books/", true) + entry(root + "book%20one.txt", false)))
            }
        }.use { fixture ->
            val rows = fixture.http().list("")
            assertThat(rows.map { it.path }).containsExactly("books/", "book%20one.txt")
            assertThat(rows.last().name).isEqualTo("book one.txt")
            assertThat(fixture.methods).containsExactly("PROPFIND")
        }
    }

    @Test fun `Digest challenge computes authorization for NAS`() = runBlocking {
        Fixture { exchange, _ ->
            val authorization = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            if (!authorization.startsWith("Digest ")) {
                exchange.responseHeaders.add(
                    "WWW-Authenticate",
                    """Digest realm="nas", nonce="nonce", qop="auth", algorithm=SHA-256""",
                )
                exchange.reply(401)
            } else {
                val values = Regex("""([a-z]+)=(?:"([^"]*)"|([^, ]+))""").findAll(authorization)
                    .associate { it.groupValues[1] to (it.groups[2]?.value ?: it.groupValues[3]) }
                fun hash(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                val expected =
                    hash(
                        "${hash(
                            "reader:nas:secret",
                        )}:nonce:00000001:${values["cnonce"]}:auth:${hash("PROPFIND:/dav/")}",
                    )
                assertThat(values["response"]).isEqualTo(expected)
                exchange.reply(207, wrap(""))
            }
        }.use { fixture -> assertThat(fixture.http().list("")).isEmpty() }
    }

    @Test fun `listing cannot escape root or redirect credentials to another authority`() = runBlocking {
        Fixture { exchange, _ ->
            exchange.reply(207, wrap(entry("http://other.invalid/book.txt", false)))
        }.use { fixture ->
            assertThat(runCatching { fixture.http().list("") }.exceptionOrNull()?.message).contains("根目录")
        }
        Fixture { exchange, _ ->
            exchange.responseHeaders.add("Location", "http://other.invalid/book.txt")
            exchange.reply(302)
        }.use { fixture ->
            assertThat(runCatching { fixture.http().list("") }.exceptionOrNull()?.message).contains("根目录")
        }
    }

    @Test fun `short chunked file without extension uses response filename and exact bytes`() = runBlocking {
        Fixture { exchange, _ ->
            exchange.responseHeaders.add(
                "Content-Disposition",
                "attachment; filename*=UTF-8''%E4%B9%A6%2B%E4%B8%80.txt",
            )
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.use { it.write("正文只有几行".toByteArray()) }
        }.use { fixture ->
            val file = LibraryHttp().download(fixture.url + "download?id=1", temporary.newFolder())!!
            assertThat(file.name).isEqualTo("书+一.txt")
            assertThat(file.readText()).isEqualTo("正文只有几行")
        }
    }

    @Test fun `HTML is a detail branch and cannot be imported as TXT`() = runBlocking {
        Fixture { exchange, _ ->
            exchange.reply(200, "<!DOCTYPE html><html>login</html>", "text/html")
        }.use { fixture ->
            assertThat(LibraryHttp().download(fixture.url + "file.txt", temporary.newFolder())).isNull()
            assertThat(
                runCatching {
                    LibraryHttp().download(fixture.url + "file.txt", temporary.newFolder(), forceFile = true)
                }
                    .exceptionOrNull()?.message,
            ).contains("登录页")
        }
    }

    @Test fun `strong ETag permits range retry and verifies resumed bytes`() = runBlocking {
        Fixture { exchange, _ ->
            assertThat(exchange.requestHeaders.getFirst("Range")).isEqualTo("bytes=3-")
            assertThat(exchange.requestHeaders.getFirst("If-Range")).isEqualTo("\"version1\"")
            assertThat(exchange.requestHeaders.getFirst("If-Match")).isEqualTo("\"version1\"")
            exchange.responseHeaders.add("Content-Range", "bytes 3-5/6")
            exchange.responseHeaders.add("ETag", "\"version1\"")
            exchange.reply(206, "def", "text/plain")
        }.use { fixture ->
            val directory = temporary.newFolder()
            java.io.File(directory, "download.part").writeText("abc")
            val file = fixture.http().download(
                "book.txt",
                directory,
                LibraryEntry("book.txt", "book.txt", false, 6, etag = "\"version1\""),
            )!!
            assertThat(file.readText()).isEqualTo("abcdef")
        }
    }

    @Test fun `upload uses conditional creation and reports conflicts`() = runBlocking {
        Fixture { exchange, _ ->
            assertThat(exchange.requestHeaders.getFirst("If-None-Match")).isEqualTo("*")
            exchange.reply(412)
        }.use { fixture ->
            val file = temporary.newFile("book.txt").apply { writeText("text") }
            assertThat(
                runCatching {
                    fixture.http().upload("book.txt", file)
                }.exceptionOrNull()?.message,
            ).contains("发生变化")
        }
    }

    @Test fun `special names are decoded once and traversal is rejected`() {
        val root = "http://nas.local:5005/reverse/dav/".toHttpUrl()
        val xml = wrap(entry("/reverse/dav/A%2BB%2520%20%26.txt", false))
        val row = DavListing.parse(root, root, xml.toByteArray()).single()
        assertThat(row.name).isEqualTo("A+B%20 &.txt")
        assertThat(row.path).isEqualTo("A%2BB%2520%20%26.txt")
        assertThat(runCatching { DavListing.resolve(root, "../outside.txt") }.isFailure).isTrue()
        assertThat(runCatching { DavListing.parse(root, root, "<!DOCTYPE x><x/>".toByteArray()) }.isFailure).isTrue()
    }

    @Test fun `ordinary text prefixes do not masquerade as binary archives`() {
        val url = "http://nas.local/download".toHttpUrl()
        for (text in listOf("7z is mentioned here", "Rar! is mentioned here", "PK is mentioned here")) {
            assertThat(LibraryHttp.fileName(url, "", "application/octet-stream", text.toByteArray()))
                .isEqualTo("download.txt")
        }
    }

    @Test fun `cancelling a stalled response closes the streaming call promptly`(): Unit = runBlocking {
        val release = java.util.concurrent.CountDownLatch(1)
        Fixture { exchange, _ ->
            exchange.responseHeaders.add("Content-Type", "text/plain")
            exchange.sendResponseHeaders(200, 4096)
            exchange.responseBody.write(65)
            exchange.responseBody.flush()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }.use { fixture ->
            try {
                val elapsed = kotlin.system.measureTimeMillis {
                    val error = runCatching {
                        kotlinx.coroutines.withTimeout(1000) {
                            LibraryHttp().download(fixture.url + "slow.txt", temporary.newFolder())
                        }
                    }.exceptionOrNull()
                    assertThat(error).isInstanceOf(kotlinx.coroutines.TimeoutCancellationException::class.java)
                }
                assertThat(elapsed).isLessThan(4000L)
            } finally {
                release.countDown()
            }
        }
    }

    private class Fixture(handler: (HttpExchange, String) -> Unit) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val methods = CopyOnWriteArrayList<String>()
        val url = "http://127.0.0.1:${server.address.port}/dav/"
        init {
            server.createContext("/") { exchange ->
                exchange.requestBody.readBytes()
                methods += exchange.requestMethod
                try {
                    handler(exchange, url)
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }
        fun http() =
            LibraryHttp(LibraryConnection(LibraryServer("test", "NAS", url, allowHttp = true), url, "reader", "secret"))
        override fun close() {
            server.stop(0)
        }
    }

    private companion object {
        fun HttpExchange.reply(code: Int, text: String = "", mime: String = "application/xml") {
            val bytes = text.toByteArray()
            responseHeaders.add("Content-Type", mime)
            sendResponseHeaders(code, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            responseBody.use { it.write(bytes) }
        }
        fun entry(href: String, folder: Boolean) = "<d:response><d:href>$href</d:href><d:propstat><d:prop>" +
            "<d:resourcetype>${if (folder) "<d:collection/>" else ""}</d:resourcetype>" +
            "<d:getcontentlength>6</d:getcontentlength><d:getetag>\"v1\"</d:getetag></d:prop>" +
            "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        fun wrap(content: String) = "<?xml version='1.0'?><d:multistatus xmlns:d='DAV:'>$content</d:multistatus>"
    }
}
