package io.shenread.engine.js

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class JsSourceCacheTest {
    @Test fun sharedRuntimeCacheSupportsBytesNumbersAndDeletionAcrossSources() {
        val key = java.util.UUID.randomUUID().toString()
        val disk = mutableMapOf<Pair<String?, String>, ByteArray>()
        val host = object : HostServices by HostServices.Empty {
            override fun sourceWriteFile(path: String, data: ByteArray, sourceKey: String?): String {
                disk[sourceKey to path] = data
                return path
            }
            override fun sourceReadFile(path: String, sourceKey: String?): ByteArray? = disk[sourceKey to path]
            override fun sourceDeleteFile(path: String, sourceKey: String?): Boolean =
                disk.remove(sourceKey to path) != null
        }
        val first = JsRuntime(host, true).apply { bind(baseUrl = "https://first.test") }
        val second = JsRuntime(host, true).apply { bind(baseUrl = "https://second.test") }
        first.evalJsOrThrow("cache.put('$key-bytes',java.strToBytes('内容'));cache.put('$key-number',42);", null)
        assertThat(second.evalJsOrThrow("java.bytesToStr(cache.getByteArray('$key-bytes'))", null)).isEqualTo("内容")
        assertThat(second.evalJsOrThrow("cache.getInt('$key-number')", null)).isEqualTo(42)
        second.evalJsOrThrow("cache.delete('$key-bytes');cache.delete('$key-number');", null)
        assertThat(first.evalJsOrThrow("cache.getByteArray('$key-bytes')", null)).isNull()
    }

    @Test fun cachePersistsStringsExpiresInSecondsAndIsolatesSources() {
        val disk = mutableMapOf<Pair<String?, String>, ByteArray>()
        val host = object : HostServices by HostServices.Empty {
            override fun sourceWriteFile(path: String, data: ByteArray, sourceKey: String?): String {
                disk[sourceKey to path] = data
                return path
            }
            override fun sourceReadFile(path: String, sourceKey: String?): ByteArray? = disk[sourceKey to path]
            override fun sourceDeleteFile(path: String, sourceKey: String?): Boolean =
                disk.remove(sourceKey to path) != null
        }
        var time = 0L
        val a = JsSourceCache(host, { "source-a" }, { time })
        val b = JsSourceCache(host, { "source-b" }, { time })
        a.delete("same-key")
        b.delete("same-key")
        a.put("same-key", "a", 2)
        b.put("same-key", "b")
        assertThat(a.getFromMemory("same-key")).isEqualTo("a")
        a.deleteMemory("same-key")
        assertThat(JsSourceCache(host, { "source-a" }, { time }).get("same-key", true)).isEqualTo("a")
        time = 2_000
        assertThat(a.get("same-key")).isNull()
        assertThat(b.get("same-key")).isEqualTo("b")
        a.putFile("cache-file", "text")
        assertThat(a.getFile("cache-file")).isEqualTo("text")
        assertThat(a.getByteArray("cache-file")).isEqualTo("text".toByteArray())
        a.put("cache-file", "二进制".toByteArray())
        assertThat(a.getFile("cache-file")).isEqualTo("二进制")
        a.delete("cache-file")
        assertThat(a.getFile("cache-file")).isNull()
        b.delete("same-key")
    }

    @Test fun cacheBindingRemainsAvailableAcrossRuleOperations() {
        val key = java.util.UUID.randomUUID().toString()
        val first = JsRuntime().apply { bind(baseUrl = "https://cache.test", cookieTag = "cache-test") }
        first.evalJsOrThrow("cache.put('$key', 'value');", null)
        val next = JsRuntime().apply { bind(baseUrl = "https://cache.test", cookieTag = "cache-test") }
        assertThat(next.evalJsOrThrow("cache.get('$key')", null)).isEqualTo("value")
        next.evalJsOrThrow("cache.delete('$key');", null)
    }
}
