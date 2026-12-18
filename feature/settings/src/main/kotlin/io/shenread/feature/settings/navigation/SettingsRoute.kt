package io.shenread.feature.settings.navigation

import kotlinx.serialization.Serializable

@Serializable
data object SettingsRoute

@Serializable
data class SettingsSectionRoute(val section: String)
