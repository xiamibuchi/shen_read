import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * feature 模块约定：Compose + Hilt + 常用 core 依赖 + Navigation。
 *
 * 应用后模块的 build.gradle.kts 只需要：
 *   plugins { alias(libs.plugins.shenread.android.feature) }
 * 以及模块特有的依赖。
 */
class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("shenread.android.library.compose")
        pluginManager.apply("shenread.android.hilt")
        pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")

        dependencies {
            "implementation"(project(":core:model"))
            "implementation"(project(":core:common"))
            "implementation"(project(":core:ui"))
            "implementation"(project(":core:designsystem"))
            "implementation"(project(":core:domain"))

            "implementation"(catalog.lib("androidx-navigation-compose"))
            "implementation"(catalog.lib("hilt-lifecycle-viewmodel-compose"))
            "implementation"(catalog.lib("androidx-lifecycle-runtime-ktx"))
            "implementation"(catalog.lib("kotlinx-serialization-json"))
        }
    }
}
