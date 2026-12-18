package io.shenread.feature.bookshelf.navigation

import kotlinx.serialization.Serializable

/**
 * 书架路由（类型安全导航，Navigation Compose 2.8+）。
 *
 * 独立成文件是为了满足 detekt 的 MatchingDeclarationName：
 * 当文件内只有一个顶层声明时，文件名必须与之一致。
 */
@Serializable
data object BookshelfRoute
