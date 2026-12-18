package io.shenread.core.data.repository

import android.content.Context
import com.google.gson.Gson
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shenread.core.data.source.SourceDnsAnswer
import io.shenread.core.data.source.SourceDnsResolver
import io.shenread.core.data.source.dnsDomain
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetAddress
import javax.inject.Inject
import javax.inject.Singleton

data class SourceDnsPolicy(val domain: String, val provider: String, val enabled: Boolean = true, val verifiedAt: Long)
data class SourceDnsCandidate(val answer: SourceDnsAnswer, val sourceName: String, val stage: String)

/** The list stores consent and resolver policy, never permanent CDN addresses. */
@Singleton
class SourceDnsRepository @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("source-dns-policies", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val resolver = SourceDnsResolver()
    private data class Cached(val answer: SourceDnsAnswer?, val until: Long, val failure: String? = null)
    private val cache = object : LinkedHashMap<String, Cached>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?) = size > 128
    }
    private val _policies = MutableStateFlow(load())
    val policies = _policies.asStateFlow()

    @Volatile var revision: Long = 0
        private set

    private fun load(): List<SourceDnsPolicy> = try {
        gson.fromJson(preferences.getString("policies", "[]"), Array<SourceDnsPolicy>::class.java).toList()
    } catch (_: RuntimeException) {
        emptyList()
    }

    @Synchronized private fun save(values: List<SourceDnsPolicy>) {
        check(preferences.edit().putString("policies", gson.toJson(values)).commit()) { "无法保存备用解析清单，请检查存储空间后重试" }
        _policies.value = values.sortedBy { it.domain }
        synchronized(cache) { cache.clear() }
        revision++
    }

    @Synchronized fun approve(candidates: List<SourceDnsCandidate>) {
        val additions = candidates.distinctBy { it.answer.domain }.map {
            SourceDnsPolicy(dnsDomain(it.answer.domain), it.answer.provider, verifiedAt = System.currentTimeMillis())
        }
        save(_policies.value.filterNot { old -> additions.any { it.domain == old.domain } } + additions)
    }

    @Synchronized fun setEnabled(domain: String, enabled: Boolean) = save(
        _policies.value.map {
            if (it.domain == domain) it.copy(enabled = enabled) else it
        },
    )

    @Synchronized fun remove(domain: String) = save(_policies.value.filterNot { it.domain == domain })
    fun contains(domain: String): Boolean = _policies.value.any { it.domain == domain && it.enabled }

    /** Called only on the network dispatcher/OkHttp DNS worker. Exceptions retain DNS failure semantics. */
    fun resolve(domain: String, preferred: String? = null, fresh: Boolean = false): SourceDnsAnswer {
        val key = "${dnsDomain(domain)}|${preferred.orEmpty()}"
        if (!fresh) {
            synchronized(cache) { cache[key]?.takeIf { it.until > android.os.SystemClock.elapsedRealtime() } }?.let {
                it.answer?.let { answer -> return answer }
                throw java.net.UnknownHostException(it.failure ?: "备用解析暂不可用，请稍后重试")
            }
        }
        val answer = try {
            resolver.resolve(domain, preferred)
        } catch (error: java.io.IOException) {
            synchronized(cache) {
                cache[key] =
                    Cached(null, android.os.SystemClock.elapsedRealtime() + 15_000, error.message)
            }
            throw error
        }
        if (answer.ttlSeconds > 0) {
            synchronized(cache) {
                cache[key] = Cached(answer, android.os.SystemClock.elapsedRealtime() + answer.ttlSeconds * 1000)
            }
        }
        return answer
    }

    fun lookupApproved(domain: String): List<InetAddress>? {
        val policy = _policies.value.firstOrNull { it.enabled && it.domain == domain } ?: return null
        return resolve(domain, policy.provider).addresses.map(InetAddress::getByName)
    }
}
