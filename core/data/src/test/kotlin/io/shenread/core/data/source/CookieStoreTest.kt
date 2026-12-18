package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Test

/**
 * Cookie 按书源隔离。
 *
 * 混用的后果是「登录了 A 站的书源，B 站书源带上 A 站的 Cookie」，
 * 轻则被拒，重则串号。旧实现用 tag 隔离，这里必须一致。
 */
class CookieStoreTest {

    private val site = "https://a.com/shelf"

    @After
    fun tearDown() {
        CookieStore.clearAll()
    }

    @Test
    fun `cookie set for one source is not visible to another`() {
        CookieStore.setCookieHeader("src-a", site, "token=abc")
        CookieStore.setCookieHeader("src-b", site, "token=xyz")

        assertThat(CookieStore.cookieHeader("src-a", site)).isEqualTo("token=abc")
        assertThat(CookieStore.cookieHeader("src-b", site)).isEqualTo("token=xyz")
    }

    @Test
    fun `unknown source has no cookies`() {
        CookieStore.setCookieHeader("src-a", site, "token=abc")
        assertThat(CookieStore.cookieHeader("src-other", site)).isEmpty()
    }

    @Test
    fun `same name overwrites instead of duplicating`() {
        CookieStore.setCookieHeader("src", site, "token=old")
        CookieStore.setCookieHeader("src", site, "token=new")

        val header = CookieStore.cookieHeader("src", site)
        assertThat(header).isEqualTo("token=new")
        assertThat(header.split("token=")).hasSize(2)
    }

    @Test
    fun `multiple cookies are joined`() {
        CookieStore.setCookieHeader("src", site, "a=1")
        CookieStore.setCookieHeader("src", site, "b=2")

        assertThat(CookieStore.cookieHeader("src", site)).isEqualTo("a=1; b=2")
    }

    @Test
    fun `cookie is scoped to its path`() {
        CookieStore.setCookieHeader("src", "https://a.com/api/login", "sess=1")
        // 不同路径下不应带出
        assertThat(CookieStore.cookieHeader("src", "https://b.com/x")).isEmpty()
    }

    @Test
    fun `clear drops only that source`() {
        CookieStore.setCookieHeader("src-a", site, "token=abc")
        CookieStore.setCookieHeader("src-b", site, "token=xyz")

        CookieStore.clear("src-a")

        assertThat(CookieStore.cookieHeader("src-a", site)).isEmpty()
        assertThat(CookieStore.cookieHeader("src-b", site)).isEqualTo("token=xyz")
    }

    @Test
    fun `malformed cookie string is ignored`() {
        CookieStore.setCookieHeader("src", site, "no-equals-sign")
        assertThat(CookieStore.cookieHeader("src", site)).isEmpty()
    }

    @Test
    fun `invalid url yields empty header`() {
        assertThat(CookieStore.cookieHeader("src", "not a url")).isEmpty()
    }

    @Test
    fun webViewLogoutRemovesOnlyCookiesVisibleAtTheTargetUrl() {
        val tag = "web-view"
        CookieStore.save(
            tag,
            listOf(
                Cookie.parse("https://a.com/".toHttpUrl(), "token=old; Path=/")!!,
                Cookie.parse("https://a.com/admin/".toHttpUrl(), "admin=keep; Path=/admin")!!,
                Cookie.parse("https://b.com/".toHttpUrl(), "other=keep; Path=/")!!,
            ),
        )
        CookieStore.setCookieHeader("unrelated-source", site, "token=untouched")
        CookieStore.syncWebViewCookies(tag, "https://a.com/account", null)
        assertThat(CookieStore.cookieHeader(tag, "https://a.com/account")).isEmpty()
        assertThat(CookieStore.cookieHeader(tag, "https://a.com/admin/")).isEqualTo("admin=keep")
        assertThat(CookieStore.cookieHeader(tag, "https://b.com/")).isEqualTo("other=keep")
        assertThat(CookieStore.cookieHeader("unrelated-source", site)).isEqualTo("token=untouched")
    }

    @Test
    fun changedWebViewValueKeepsKnownSecureHttpOnlyPathAndExpiry() {
        val original = Cookie.parse(
            "https://a.com/api/login".toHttpUrl(),
            "token=old; Path=/api; Secure; HttpOnly; Max-Age=3600",
        )!!
        CookieStore.save("web-view", listOf(original))
        CookieStore.syncWebViewCookies("web-view", "https://a.com/api/book", "token=new; fresh=value")
        val changed = CookieStore.snapshot("web-view").single { it.name == "token" }
        assertThat(changed.value).isEqualTo("new")
        assertThat(changed.secure).isTrue()
        assertThat(changed.httpOnly).isTrue()
        assertThat(changed.path).isEqualTo("/api")
        assertThat(changed.expiresAt).isEqualTo(original.expiresAt)
        assertThat(CookieStore.cookieHeader("web-view", "http://a.com/api/book")).doesNotContain("token=")
        assertThat(CookieStore.cookieHeader("web-view", "https://a.com/api/book")).contains("fresh=value")
    }

    @Test
    fun exactValueKeepsTheCorrectSameNamePathWhenAnotherPathDisappears() {
        val url = "https://a.com/account/book"
        CookieStore.save(
            "web-view",
            listOf(
                Cookie.parse(url.toHttpUrl(), "token=root; Path=/")!!,
                Cookie.parse(url.toHttpUrl(), "token=deep; Path=/account; Secure")!!,
            ),
        )
        CookieStore.syncWebViewCookies("web-view", url, "token=deep")
        val kept = CookieStore.snapshot("web-view").single()
        assertThat(kept.path).isEqualTo("/account")
        assertThat(kept.secure).isTrue()
        assertThat(kept.value).isEqualTo("deep")
    }
}
