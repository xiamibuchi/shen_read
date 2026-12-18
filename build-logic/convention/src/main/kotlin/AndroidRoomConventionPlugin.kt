import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * Room 约定：插件 + KSP 处理器 + schema 导出位置。
 *
 * 只允许 :core:database 应用此插件。
 * schema 目录纳入版本控制，用于后续 migration 测试。
 */
class AndroidRoomConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.google.devtools.ksp")
        pluginManager.apply("androidx.room")

        dependencies {
            "implementation"(catalog.lib("androidx-room-runtime"))
            "implementation"(catalog.lib("androidx-room-ktx"))
            "ksp"(catalog.lib("androidx-room-compiler"))
            "testImplementation"(catalog.lib("androidx-room-testing"))
        }
    }
}
