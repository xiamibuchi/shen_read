package io.shenread.core.data.source

import com.google.gson.GsonBuilder
import io.shenread.core.data.repository.RoomBookSourceRepository
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URI

/** Opt-in diagnostic, not an assertion that an external source is available. Never logs login credentials. */
class LiveAudioSourceDiagnosticTest {
    @Test(timeout = 120_000)
    fun traceSearchAndLoginResponse() = runBlocking<Unit> {
        val input = System.getenv("AUDIO_SOURCE_INPUT")
        assumeTrue("Set AUDIO_SOURCE_INPUT to one original source JSON object", !input.isNullOrBlank())
        val source = RoomBookSourceRepository.parseSourceDefinition(File(checkNotNull(input)).readText())
        val network = OkHttpHostServices(10)
        val traces = mutableListOf<Map<String, Any?>>()
        val stages = mutableListOf<Map<String, Any?>>()
        val host = object : HostServices by network {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                val response = network.fetch(spec)
                traces += mapOf(
                    "request" to address(spec.url),
                    "method" to spec.method.name,
                    "requestBody" to spec.body.takeIf { spec.url.contains("/findBookName") },
                    "status" to response.statusCode,
                    "finalUrl" to address(response.finalUrl),
                    "contentType" to response.headers.entries.firstOrNull {
                        it.key.equals("Content-Type", true)
                    }?.value,
                    "html" to response.body.orEmpty().trimStart().startsWith("<"),
                )
                return response
            }
        }
        try {
            suspend fun search(label: String, strict: Boolean, normalize: Boolean) {
                val candidate = if (normalize) {
                    source.copy(
                        searchUrl = source.searchUrl?.replace("searchKey", "{{key}}")
                            ?.replace("{{searchPage}}", "{{page}}"),
                    )
                } else {
                    source
                }
                val parser = RuleSourceParser(host).apply { strictJs = strict }
                val result = runCatching { parser.search(candidate, "三国演义", 1) }
                stages += mapOf(
                    "stage" to label,
                    "count" to result.getOrNull()?.size,
                    "error" to result.exceptionOrNull()?.message?.take(ERROR_LIMIT),
                )
            }
            search("original", strict = false, normalize = false)
            search("originalStrictJs", strict = true, normalize = false)
            search("placeholderCorrectionForDiagnosisOnly", strict = true, normalize = true)
            val first = network.fetch(
                RequestSpec(
                    source.url + "/visitorLogin",
                    method = io.shenread.engine.url.HttpMethod.POST,
                    body = "{}",
                    followRedirects = false,
                ),
            )
            stages += mapOf(
                "stage" to "visitorLoginWithoutFollowingRedirects",
                "status" to first.statusCode,
                "location" to first.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value,
            )
        } finally {
            val directory = File(checkNotNull(System.getenv("AUDIO_SOURCE_OUTPUT"))).apply { mkdirs() }
            File(directory, "engine-diagnostic.json").writeText(
                GsonBuilder().setPrettyPrinting().create().toJson(mapOf("stages" to stages, "requests" to traces)),
            )
            println("Audio diagnostic written; inspect stages, not the JUnit execution result, for availability.")
        }
    }

    private fun address(url: String): String = URI(url).let { "${it.scheme}://${it.rawAuthority}${it.rawPath}" }

    private companion object {
        const val ERROR_LIMIT = 500
    }
}
