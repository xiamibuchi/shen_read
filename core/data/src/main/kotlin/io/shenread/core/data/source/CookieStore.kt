package io.shenread.core.data.source

import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 按书源隔离的 Cookie 仓库。
 *
 * 为什么必须隔离：不同书源的 Cookie 混在一起会互相顶掉登录态。
 * 旧实现用 `tag` 区分，这里保持一致 —— `tag` 就是书源 URL。
 *
 * 存的是 OkHttp 的 [Cookie]（自带 domain/path/expiry 匹配），
 * 而不是裸字符串，这样 `getCookie(url)` 能正确按路径和过期时间过滤。
 */
object CookieStore {

    private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

    @Volatile var onChanged: (() -> Unit)? = null

    fun snapshot(tag: String): List<Cookie> = store[tag]?.let { list ->
        synchronized(list) { list.filter { it.expiresAt >= System.currentTimeMillis() } }
    }.orEmpty()

    fun snapshotAll(): Map<String, List<Cookie>> = store.keys.associateWith(::snapshot)

    fun replace(tag: String, cookies: List<Cookie>) {
        require(cookies.size <= MAX_PER_TAG) { "每个书源最多保存 500 条 Cookie" }
        store[tag] = cookies.filter { it.expiresAt >= System.currentTimeMillis() }.toMutableList()
        onChanged?.invoke()
    }

    /** 每个 tag 最多保留的条数，防止长时间运行内存无限增长。 */
    private const val MAX_PER_TAG = 500

    fun load(tag: String, url: HttpUrl): List<Cookie> {
        val list = store[tag] ?: return emptyList()
        val now = System.currentTimeMillis()
        synchronized(list) {
            list.removeAll { it.expiresAt < now }
            return list.filter { it.expiresAt >= now && it.matches(url) }
        }
    }

    fun save(tag: String, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val list = store.computeIfAbsent(tag) { arrayListOf() }
        val now = System.currentTimeMillis()
        synchronized(list) {
            cookies.forEach { incoming ->
                // 同 name+domain+path 视为同一条，覆盖而不是追加
                list.removeAll {
                    it.name == incoming.name &&
                        it.domain == incoming.domain &&
                        it.path == incoming.path
                }
                if (incoming.expiresAt >= now) list.add(incoming)
            }
            while (list.size > MAX_PER_TAG) list.removeAt(0)
        }
        onChanged?.invoke()
    }

    /** JS `cookie.getCookie(url)` 的返回值：`k1=v1; k2=v2`。 */
    fun cookieHeader(tag: String, url: String): String {
        val parsed = url.toHttpUrlOrNull() ?: return ""
        return load(tag, parsed).joinToString("; ") { "${it.name}=${it.value}" }
    }

    /**
     * JS `cookie.setCookie(url, cookieString)`。
     *
     * 传进来的是裸 `k=v; k2=v2`，需要按 `url` 的 domain/path 解析成 [Cookie]。
     * 解析失败就静默丢弃 —— JS 侧不应因为一个畸形 cookie 抛异常。
     */
    fun setCookieHeader(tag: String, url: String, cookieString: String) {
        val parsed = url.toHttpUrlOrNull() ?: return
        cookieString.split(';')
            .map { it.trim() }
            .filter { it.contains('=') }
            .forEach { pair ->
                val cookie = Cookie.parse(parsed, pair) ?: return@forEach
                save(tag, listOf(cookie))
            }
    }

    /**
     * Reconcile a WebView Cookie header for one URL, including cookies removed by logout.
     * Existing attributes are retained where known. A header cannot reveal new cookies' original
     * Domain/Path/expiry or disambiguate every same-name/path combination; new items use Cookie.parse.
     * This changes only this source's store, never Android's shared CookieManager.
     */
    fun syncWebViewCookies(tag: String, url: String, header: String?) {
        val parsed = url.toHttpUrlOrNull() ?: return
        val incoming = header.orEmpty().split(';').mapNotNull { Cookie.parse(parsed, it.trim()) }.toMutableList()
        val list = store.computeIfAbsent(tag) { arrayListOf() }
        synchronized(list) {
            val visible = list.filter { it.matches(parsed) }
            val merged = preserveWebViewAttributes(visible, incoming)
            list.removeAll { it.matches(parsed) }
            val untouched = list.map(::cookieIdentity).toSet()
            val additions = merged.filterNot { cookieIdentity(it) in untouched }.distinctBy(::cookieIdentity)
            list.addAll(additions.take((MAX_PER_TAG - list.size).coerceAtLeast(0)))
        }
        onChanged?.invoke()
    }

    private fun preserveWebViewAttributes(visible: List<Cookie>, incoming: MutableList<Cookie>): List<Cookie> {
        val preserved = linkedMapOf<Cookie, Cookie>()
        // Allocate exact values first so a root-path cookie cannot steal a same-name deeper cookie.
        visible.forEach { known ->
            val index = incoming.indexOfFirst { it.name == known.name && it.value == known.value }
            if (index >= 0) {
                incoming.removeAt(index)
                preserved[known] = known
            }
        }
        visible.filterNot(preserved::containsKey).forEach { known ->
            val index = incoming.indexOfFirst { it.name == known.name }
            if (index >= 0) preserved[known] = known.newBuilder().value(incoming.removeAt(index).value).build()
        }
        return visible.mapNotNull(preserved::get) + incoming
    }

    private fun cookieIdentity(cookie: Cookie): Triple<String, String, String> =
        Triple(cookie.name, cookie.domain, cookie.path)

    /** 清除某个 URL 命中的 Cookie（书源 `cookie.removeCookie(url)` 的落点）。 */
    fun remove(tag: String, url: String) {
        val parsed = url.toHttpUrlOrNull() ?: return
        val list = store[tag] ?: return
        synchronized(list) { list.removeAll { it.matches(parsed) } }
        onChanged?.invoke()
    }

    fun clear(tag: String) {
        store.remove(tag)
        onChanged?.invoke()
    }

    fun clearAll() {
        store.clear()
        onChanged?.invoke()
    }
}
