package io.shenread.feature.source.login

import kotlinx.serialization.Serializable

/**
 * 登录页路由。
 *
 * 带 `sourceUrl` 参数：登录是**按书源**进行的，Cookie 也按书源隔离，
 * 所以必须知道登的是哪个源。
 */
@Serializable
data class LoginRoute(val sourceUrl: String)
