package io.shenread.core.data.translation

import com.google.gson.Gson
import com.google.gson.JsonParser
import io.shenread.core.model.translation.TranslationResponseFormat
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiCompatibleTextTranslationProviderTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun sendsOpenAiCompatibleRequestAndMapsOrderedTranslations() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"{\"translations\":[{\"id\":\"t0\",\"translation\":\"你好\"},{\"id\":\"t1\",\"translation\":\"世界\"}]}"}}]}""",
            ),
        )
        val provider = OpenAiCompatibleTextTranslationProvider(
            baseUrl = server.url("/v1").toString(),
            apiKey = "test-key",
            model = "test-model",
        )

        assertEquals(listOf("你好", "世界"), provider.translate("ja", "zh-CN", listOf("こんにちは", "世界")))
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("test-model"))
        assertTrue(body.contains("こんにちは"))
        assertTrue(body.contains("zh-CN"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun acceptsPlainRepliesAndKeepsOneResultPerBlock() = runTest {
        server.enqueue(reply("你好\n再见"))
        server.enqueue(reply("世界"))
        val provider = plainProvider()

        val result = provider.translate("ja", "zh-CN", listOf("こんにちは\nさようなら", "世界"))

        assertEquals(listOf("你好\n再见", "世界"), result)
        assertEquals(2, server.requestCount)
        val first = userPrompt()
        val second = userPrompt()
        assertTrue(first.contains("from ja into zh-CN"))
        assertTrue(first.endsWith("こんにちは\nさようなら"))
        assertTrue(second.endsWith("世界"))
        assertTrue("こんにちは" !in second)
    }

    @Test
    fun rejectsBlankPlainRepliesWithoutGuessingAnotherFormat() = runTest {
        server.enqueue(reply(" \n"))

        val result = runCatching { plainProvider().translate("auto", "zh-CN", listOf("Hello")) }

        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertEquals(1, server.requestCount)
        assertTrue(userPrompt().startsWith("Translate the text below into zh-CN."))
    }

    private fun plainProvider() = OpenAiCompatibleTextTranslationProvider(
        baseUrl = server.url("/v1").toString(),
        apiKey = "test-key",
        model = "test-model",
        responseFormat = TranslationResponseFormat.PLAIN_TEXT,
    )

    private fun reply(content: String): MockResponse = MockResponse().setBody(
        Gson().toJson(mapOf("choices" to listOf(mapOf("message" to mapOf("content" to content))))),
    )

    private fun userPrompt(): String {
        val body = JsonParser.parseString(server.takeRequest().body.readUtf8()).asJsonObject
        val messages = body.getAsJsonArray("messages")
        assertEquals(1, messages.size())
        assertEquals("user", messages[0].asJsonObject.get("role").asString)
        return messages[0].asJsonObject.get("content").asString
    }
}
