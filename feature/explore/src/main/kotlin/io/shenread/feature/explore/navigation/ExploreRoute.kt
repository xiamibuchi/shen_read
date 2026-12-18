package io.shenread.feature.explore.navigation

import kotlinx.serialization.Serializable

@Serializable
data object ExploreRoute

@Serializable
data class ExploreBooksRoute(val sourceUrl: String, val title: String, val groupUrl: String)
