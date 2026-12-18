package io.shenread.core.model.settings

enum class AppTheme(val label: String) {
    SYSTEM("系统取色"),
    GREEN("墨绿"),
    BLUE("海蓝"),
    PURPLE("鸢紫"),
    ROSE("胭脂"),
    AMBER("麦穗"),
    GRAPHITE("石墨"),
}

enum class AppDarkMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

data class AppAppearance(val theme: AppTheme = AppTheme.SYSTEM, val darkMode: AppDarkMode = AppDarkMode.SYSTEM) {
    fun isDark(systemDark: Boolean): Boolean = when (darkMode) {
        AppDarkMode.SYSTEM -> systemDark
        AppDarkMode.LIGHT -> false
        AppDarkMode.DARK -> true
    }
}
