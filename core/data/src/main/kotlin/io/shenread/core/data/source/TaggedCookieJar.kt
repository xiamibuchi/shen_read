package io.shenread.core.data.source

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * 把 OkHttp 的 Cookie 存取转发到按书源隔离的 [CookieStore]。
 *
 * `tag` 为 null 时用空串 —— 无书源上下文的请求（如 JS `ajax` 到第三方）
 * 共用一份「无主」Cookie，至少不会污染具体书源。
 */
internal class TaggedCookieJar(private val tag: String?) : CookieJar {

    private val key = tag.orEmpty()

    override fun loadForRequest(url: HttpUrl): List<Cookie> = if (tag ==
        null
    ) {
        emptyList()
    } else {
        CookieStore.load(key, url)
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (tag != null) CookieStore.save(key, cookies)
    }
}
