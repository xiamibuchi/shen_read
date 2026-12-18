package io.shenread.feature.source.navigation

import kotlinx.serialization.Serializable

@Serializable
data class SourceRoute(val sourceUrl: String? = null, val check: Boolean = false)
