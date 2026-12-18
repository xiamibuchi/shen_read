package io.shenread.core.data.dictionary

import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class DictionaryHttpClientTest {
    @Test fun serviceUnavailableDoesNotResendTheRequest() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            server.enqueue(MockResponse().setBody("Unexpected retry"))
            val request = Request.Builder().url(server.url("/index.json")).build()

            val error = assertThrows(IOException::class.java) {
                DictionaryStore.httpClient().newCall(request).execute().close()
            }

            assertEquals("词典服务器返回 HTTP 503", error.message)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun redirectsStillReachTheAsset() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/asset"))
            server.enqueue(MockResponse().setBody("Dictionary"))
            val request = Request.Builder().url(server.url("/release")).build()

            DictionaryStore.httpClient().newCall(request).execute().use { response ->
                assertEquals("Dictionary", response.body.string())
            }
            assertEquals(2, server.requestCount)
        }
    }
}
