import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

/**
 * 给 Library 模块开启 Jetpack Compose + Material3。
 * 统一在此声明 Compose 依赖，模块无需重复写 BOM。
 */
class AndroidLibraryComposeConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("shenread.android.library")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")

        extensions.configure<LibraryExtension> {
            buildFeatures.compose = true
        }

        dependencies {
            val bom = platform(catalog.lib("androidx-compose-bom"))
            "implementation"(bom)
            "androidTestImplementation"(bom)

            "implementation"(catalog.lib("androidx-compose-ui"))
            "implementation"(catalog.lib("androidx-compose-ui-graphics"))
            "implementation"(catalog.lib("androidx-compose-ui-tooling-preview"))
            "implementation"(catalog.lib("androidx-compose-material3"))
            "implementation"(catalog.lib("androidx-lifecycle-runtime-compose"))
            "implementation"(catalog.lib("androidx-lifecycle-viewmodel-compose"))

            "debugImplementation"(catalog.lib("androidx-compose-ui-tooling"))
            "debugImplementation"(catalog.lib("androidx-compose-ui-test-manifest"))
            "androidTestImplementation"(catalog.lib("androidx-compose-ui-test-junit4"))
        }
    }
}
