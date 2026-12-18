import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * Hilt 约定：统一插件与 ksp 处理器声明。
 */
class AndroidHiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.google.devtools.ksp")
        pluginManager.apply("com.google.dagger.hilt.android")

        // Restored KSP configurations can lose generated Hilt sources on this toolchain.
        // Keep task-output caching, but configure symbol-processing tasks from the live project.
        tasks.configureEach {
            if (name.startsWith("ksp") && name.endsWith("Kotlin")) {
                notCompatibleWithConfigurationCache("KSP/Hilt generated sources require a fresh project configuration")
            }
        }

        dependencies {
            "implementation"(catalog.lib("hilt-android"))
            "ksp"(catalog.lib("hilt-compiler"))
        }
    }
}
