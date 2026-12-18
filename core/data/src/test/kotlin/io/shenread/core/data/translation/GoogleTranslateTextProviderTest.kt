package io.shenread.core.data.translation

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class GoogleTranslateTextProviderTest {
    @Test fun normalizesArchaicDialogueWithoutChangingOrdinaryJapanese() = runTest {
        MockWebServer().use { server ->
            val texts = listOf(
                "「無事でよかった」",
                "「ぬしがその麦を持っとる限りわっちは死にはせんがな」",
                "池のぬしが水面に姿を現した。",
            )
            repeat(texts.size) {
                server.enqueue(MockResponse().setBody("""[[["译文","原文"]],null,"ja"]"""))
            }
            server.start()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val url = server.url(request.url.encodedPath).newBuilder()
                    .encodedQuery(request.url.encodedQuery)
                    .build()
                chain.proceed(request.newBuilder().url(url).build())
            }.build()

            GoogleTranslateTextProvider(client).translate("ja", "zh-CN", texts)

            val queries = texts.map { server.takeRequest().requestUrl?.queryParameter("q") }
            assertEquals(
                listOf(texts.first(), "「あなたがその麦を持っている限り私は死にはせんがな」", texts.last()),
                queries,
            )
        }
    }

    @Test fun joinsEveryTranslatedSegment() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """[[["First sentence.","一。"],[" Second sentence.","二。"],[null,"metadata"],["\nThird.","三。"]],null,"ja"]""",
                ),
            )
            server.start()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request().newBuilder().url(server.url("/translate_a/single")).build()
                chain.proceed(request)
            }.build()
            val provider = GoogleTranslateTextProvider(client)

            assertEquals(
                listOf("First sentence. Second sentence.\nThird."),
                provider.translate("ja", "en", listOf("一。二。三。")),
            )
        }
    }
}
