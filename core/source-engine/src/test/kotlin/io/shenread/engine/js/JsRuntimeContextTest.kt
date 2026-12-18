package io.shenread.engine.js

import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executors

class JsRuntimeContextTest {
    @Test(timeout = TEST_TIMEOUT_MS)
    fun synchronousBridgeDoesNotBlockTheCallersSingleThreadDispatcher() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { dispatcher ->
            withContext(dispatcher) {
                val host = object : HostServices by HostServices.Empty {
                    override suspend fun fetch(spec: RequestSpec): HttpResult {
                        delay(RESPONSE_DELAY_MS)
                        return HttpResult(spec.url, spec.url, "body", 200)
                    }
                }
                val runtime = JsRuntime(host, true, currentCoroutineContext())
                assertEquals("body", runtime.evalJsOrThrow("java.ajax('https://test.example')", null))
            }
        }
    }

    private companion object {
        const val TEST_TIMEOUT_MS = 5000L
        const val RESPONSE_DELAY_MS = 20L
    }
}
