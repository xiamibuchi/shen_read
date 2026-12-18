package io.shenread.app

import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.model.source.BookSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.concurrent.thread

/** Run against -PengineReleaseProbe=true to exercise the actual R8-optimized application graph. */
@HiltAndroidTest
class EngineReleaseCompatibilityTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @Inject lateinit var parser: SourceParser

    @Test fun sourceCacheRawResponseAndNestedScriptMethodsSurviveOptimization() = runBlocking {
        hilt.inject()
        val requestLine = AtomicReference<String>()
        ServerSocket(0).use { server ->
            val worker = thread(isDaemon = true) {
                val connection = runCatching { server.accept() }.getOrNull() ?: return@thread
                connection.use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    requestLine.set(input.readLine())
                    val headers = generateSequence { input.readLine() }.takeWhile(String::isNotEmpty).toList()
                    val size = headers.firstOrNull { it.startsWith("Content-Length:", true) }
                        ?.substringAfter(':')?.trim()?.toInt() ?: 0
                    repeat(size) { input.read() }
                    socket.getOutputStream().apply {
                        val responseHeaders = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                            "Content-Length: 3\r\nConnection: close\r\n\r\n"
                        write(responseHeaders.toByteArray())
                        write(byteArrayOf(0, -1, -128))
                        flush()
                    }
                }
            }
            val url = "http://127.0.0.1:${server.localPort}"
            val key = "release-probe-" + java.util.UUID.randomUUID()
            val source = BookSource(
                url,
                "Release 引擎回归",
                header = """{"X-Fixture":"release"}""",
                eventListener = true,
                loginUi = """[{"name":"account","default":"fixture"}]""",
                jsLib = "function sharedHelper(){return 'helper'}",
                ruleContent = BookSource.ContentRule(
                    callBackJs = """
                    (function(){try {
                      if(String(source.getHeaderMap().get('X-Fixture'))!=='release') throw Error('source header');
                      if(String(source.getHeaderMap('MD3-UA').get('User-Agent'))!=='MD3-UA') throw Error('MD3 overload');
                      if(String(source.getLoginInfoMap().get('account'))!=='fixture') throw Error('login defaults');
                      source.setTemporaryVariable('temp');
                      if(String(source.getTemporaryVariable())!=='temp') throw Error('temporary');
                      if(String(source.evalJS('sharedHelper()'))!=='helper') throw Error('source eval');
                      if(String(source.evalJS("java.md5Encode('abc')"))!=='900150983cd24fb0d6963f7d28e17f72') throw Error('delegate');
                      cache.put('$key',java.strToBytes('字节'));
                      if(String(java.bytesToStr(cache.getByteArray('$key')))!=='字节') throw Error('binary cache');
                      cache.put('$key-n',42);
                      if(cache.getInt('$key-n')!=42) throw Error('number cache');
                      var response=source.get('$url/raw',{'X-Fixture':'request'});
                      if(String(response.raw().request().method())!=='GET') throw Error('raw request');
                      if(response.raw().body().bytes()[1]!=-1) throw Error('raw bytes');
                      if(response.raw().body().bytes()[2]!=-128) throw Error('repeat raw bytes');
                      source.refreshExplore();source.refreshJSLib();source.putConcurrent('');
                      return true;
                    } finally {
                      cache.delete('$key');cache.delete('$key-n');source.removeLoginInfo();source.setTemporaryVariable(null);
                    }})();
                    """.trimIndent(),
                ),
            )
            assertTrue(parser.sourceEvent(source, "clickCustomButton", null, null, null))
            worker.join(2000)
            assertEquals("GET /raw HTTP/1.1", requestLine.get())
        }
    }

    @Test fun sharedCacheSurvivesProcessRestart() = runBlocking {
        val phase = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("cachePhase")
        org.junit.Assume.assumeTrue("Explicit write/read phases are required", phase in listOf("write", "read"))
        hilt.inject()
        val key = "__engine_cross_process_cache_probe__"
        val script = if (phase == "write") {
            "cache.put('$key',java.strToBytes('持久缓存'));cache.put('$key-n',987);true;"
        } else {
            """(function(){try{
              if(String(java.bytesToStr(cache.getByteArray('$key')))!=='持久缓存') throw Error('binary persistence');
              if(cache.getInt('$key-n')!=987) throw Error('numeric persistence');
              return true;
            }finally{cache.delete('$key');cache.delete('$key-n');}})();
            """.trimIndent()
        }
        assertTrue(
            parser.sourceEvent(
                BookSource(
                    "https://engine-cache-probe.invalid",
                    "跨进程缓存",
                    eventListener = true,
                    ruleContent = BookSource.ContentRule(callBackJs = script),
                ),
                "clickCustomButton",
                null,
                null,
                null,
            ),
        )
    }
}
