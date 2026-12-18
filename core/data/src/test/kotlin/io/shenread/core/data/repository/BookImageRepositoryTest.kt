package io.shenread.core.data.repository

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.source.BookImageRequest
import io.shenread.core.model.source.BookSource
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class BookImageRepositoryTest {
    private val sources = mockk<BookSourceRepository>()
    private val books = mockk<BookRepository>()
    private val host = mockk<HostServices>(relaxed = true)
    private val repository = SourceBookImageRepository(sources, books, host, Dispatchers.Unconfined)
    private val url = "https://images.test/cover.png"
    private val sourceUrl = "https://books.test"
    private var source = BookSource(sourceUrl, "测试源")
    private val payload = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    private fun setup(bytes: ByteArray = payload) {
        coEvery { sources.getSource(sourceUrl) } answers { source }
        coEvery { host.fetchBytes(any<RequestSpec>()) } returns bytes
        every { host.getCookie(any(), any()) } returns "sid=one"
    }

    @Test fun `plain images retain source headers cookies and bytes`() = runTest {
        setup()
        source = source.copy(header = """{"Referer":"https://books.test/"}""")
        val image = repository.prepare(BookImageRequest(url, sourceUrl))
        assertThat(repository.load(image)).isEqualTo(payload)
        io.mockk.coVerify {
            host.fetchBytes(
                match<RequestSpec> {
                    it.headers["Referer"] == "https://books.test/" && it.cookieTag == sourceUrl
                },
            )
        }
        source = source.copy(enabledCookieJar = false)
        repository.load(repository.prepare(BookImageRequest(url, sourceUrl)))
        io.mockk.coVerify { host.fetchBytes(match<RequestSpec> { it.cookieTag == null }) }
    }

    @Test fun `AES encrypted cover uses stream src jsLib and source bindings`() = runTest {
        val key = "0123456789abcdef"
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"))
        setup(cipher.doFinal(payload))
        source = source.copy(
            jsLib = "function decryptImage(input) {" +
                "return Packages.cn.hutool.crypto.SecureUtil.aes(java.strToBytes('$key')).decrypt(input); }",
            coverDecodeJs = "if (String(src) !== '$url' || String(source.name) !== '测试源') throw 'bindings';" +
                "decryptImage(result);",
            ruleContent = BookSource.ContentRule(imageDecode = "throw 'wrong rule'"),
        )
        assertThat(repository.load(repository.prepare(BookImageRequest(url, sourceUrl)))).isEqualTo(payload)
    }

    @Test fun `manga uses byte array book and its own decode rule`() = runTest {
        setup(byteArrayOf(0, 0) + payload)
        val id = BookId("book-1")
        coEvery { books.getBook(id) } returns Book(
            id, "漫画", "作者", sourceUrl, null, null, 0, 0, null, null, 0,
        )
        source = source.copy(
            coverDecodeJs = "throw 'wrong rule'",
            ruleContent = BookSource.ContentRule(
                imageDecode = "if (String(book.name) !== '漫画' || String(src) !== '$url') throw 'bindings';" +
                    "java.hexDecodeToByteArray('89504e470d0a1a0a');",
            ),
        )
        val image = repository.prepare(BookImageRequest(url, bookId = id, isCover = false))
        assertThat(repository.load(image)).isEqualTo(payload)
    }

    @Test fun `data URLs also pass through image decode as bytes`() = runTest {
        setup()
        source = source.copy(ruleContent = BookSource.ContentRule(imageDecode = "result[0] = -119; result;"))
        val data = "data:image/png;base64," + Base64.getEncoder().encodeToString(byteArrayOf(0) + payload.drop(1))
        assertThat(repository.load(repository.prepare(BookImageRequest(data, sourceUrl, isCover = false))))
            .isEqualTo(payload)
        io.mockk.coVerify(exactly = 0) { host.fetchBytes(any<RequestSpec>()) }
    }

    @Test fun `cache identity separates sources kinds cookies and rule updates`() = runTest {
        setup()
        val request = BookImageRequest(url, sourceUrl)
        val key = repository.prepare(request).cacheKey
        assertThat(repository.prepare(request).cacheKey).isEqualTo(key)
        assertThat(repository.prepare(request.copy(isCover = false)).cacheKey).isNotEqualTo(key)
        source = source.copy(coverDecodeJs = "result")
        assertThat(repository.prepare(request).cacheKey).isNotEqualTo(key)
        source = source.copy(coverDecodeJs = null)
        every { host.getCookie(any(), any()) } returns "sid=two"
        assertThat(repository.prepare(request).cacheKey).isNotEqualTo(key)
    }

    @Test fun `bad decode is an error and never falls back to encrypted bytes`() = runTest {
        setup()
        for (script in listOf("throw 'broken'", "'not bytes'", "null")) {
            source = source.copy(coverDecodeJs = script)
            val image = repository.prepare(BookImageRequest(url, sourceUrl))
            val failure = runCatching { repository.load(image) }.exceptionOrNull()
            assertThat(failure).isInstanceOf(IllegalStateException::class.java)
        }
    }

    @Test fun `network cancellation propagates`() = runTest {
        setup()
        coEvery { host.fetchBytes(any<RequestSpec>()) } throws CancellationException("cancelled")
        val image = repository.prepare(BookImageRequest(url, sourceUrl))
        assertThat(runCatching { repository.load(image) }.exceptionOrNull())
            .isInstanceOf(CancellationException::class.java)
    }

    @Test fun `dynamic source headers and image URL options are combined`() = runTest {
        setup()
        source = source.copy(header = "@js:({Referer: 'https://books.test/'})")
        val rawUrl = """$url,{"headers":{"X-Image":"yes"}}"""
        val image = repository.prepare(BookImageRequest(rawUrl, sourceUrl))
        assertThat(image.url).isEqualTo(url)
        assertThat(image.headers).containsEntry("Referer", "https://books.test/")
        assertThat(image.headers).containsEntry("X-Image", "yes")
        assertThat(repository.load(image)).isEqualTo(payload)
    }
}
