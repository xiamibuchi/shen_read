package io.shenread.feature.settings.navigation

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.shenread.core.ui.component.PageBackHandler
import io.shenread.feature.settings.SettingsScreen
import io.shenread.feature.settings.SettingsSection

fun NavController.navigateToSettingsSection(section: SettingsSection) = navigate(SettingsSectionRoute(section.name))

fun NavGraphBuilder.settingsScreen(
    onBack: () -> Unit,
    onSources: () -> Unit,
    onReplaceRules: () -> Unit,
    onDownloads: () -> Unit = {},
    onSection: (SettingsSection) -> Unit = {},
    onBookshelf: () -> Unit = {},
    biometricAvailable: Boolean = false,
    onBiometricRequest: (Boolean, () -> Unit) -> Unit = { _, _ -> },
) {
    composable<SettingsRoute> {
        PageBackHandler(onBack)
        io.shenread.core.designsystem.component.RootPage(index = 2) {
            SettingsScreen(
                onBack,
                onSources,
                onReplaceRules,
                onDownloads = onDownloads,
                onSection = onSection,
                biometricAvailable = biometricAvailable,
                onBiometricRequest = onBiometricRequest,
            )
        }
    }
    composable<SettingsSectionRoute> { entry ->
        PageBackHandler(onBack)
        SettingsScreen(
            onBack,
            onSources,
            onReplaceRules,
            onDownloads = onDownloads,
            section = SettingsSection.valueOf(entry.toRoute<SettingsSectionRoute>().section),
            onBookshelf = onBookshelf,
            biometricAvailable = biometricAvailable,
            onBiometricRequest = onBiometricRequest,
        )
    }
}
