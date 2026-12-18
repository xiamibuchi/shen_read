package io.shenread.core.data.source

import io.shenread.engine.url.RequestSpec
import javax.inject.Inject
import javax.inject.Singleton

/** 登录请求的成功状态区间（含重定向：站点常在 302 后才 Set-Cookie）。 */
private val SUCCESS_RANGE = 200..399

/** 登录请求结果。 */
data class LoginSubmitResult(val success: Boolean, val statusCode: Int, val error: String? = null)

/**
 * 提交书源的登录表单。
 *
 * 放在数据层而不是 UI 层：它本质是一次带 Cookie 的 HTTP 请求，
 * 而 `HttpResult` / `RequestSpec` 这些引擎类型不该出现在 feature 模块里
 * （Konsist 也守这条边界）。
 *
 * 书源约定：把表单字段拼到 `loginUrl` 的查询参数上发一次请求，
 * 服务端 `Set-Cookie` 之后就算登录成功。**不看响应体** ——
 * 各站返回格式千差万别，"有没有登录成功"只能看 Cookie 是否落地。
 */
interface LoginService {
    suspend fun submit(loginUrl: String, params: Map<String, String>): LoginSubmitResult
    suspend fun submitForSource(sourceUrl: String, loginUrl: String, params: Map<String, String>): LoginSubmitResult =
        submit(loginUrl, params)
}

@Singleton
class OkHttpLoginService @Inject constructor(private val host: OkHttpHostServices) : LoginService {

    override suspend fun submit(loginUrl: String, params: Map<String, String>): LoginSubmitResult =
        submitForSource(loginUrl, loginUrl, params)

    override suspend fun submitForSource(
        sourceUrl: String,
        loginUrl: String,
        params: Map<String, String>,
    ): LoginSubmitResult {
        val query = params.entries.joinToString("&") { (key, value) ->
            key + "=" + java.net.URLEncoder.encode(value, "UTF-8")
        }
        val url = when {
            query.isEmpty() -> loginUrl
            loginUrl.contains('?') -> "$loginUrl&$query"
            else -> "$loginUrl?$query"
        }

        val result = runCatching { host.fetch(RequestSpec(url = url, cookieTag = sourceUrl)) }.getOrNull()
            ?: return LoginSubmitResult(false, 0, "请求未能发出")

        return when {
            result.error != null -> LoginSubmitResult(false, result.statusCode, result.error)
            result.statusCode in SUCCESS_RANGE -> LoginSubmitResult(true, result.statusCode)
            else -> LoginSubmitResult(false, result.statusCode, "HTTP ${result.statusCode}")
        }
    }
}
