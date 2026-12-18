import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies

/**
 * Android Library 约定插件。
 * 应用后自动获得：SDK 版本、JVM 21、ABI 过滤、packaging、测试依赖、lint 配置。
 */
class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.library")

        extensions.configure<LibraryExtension> {
            configureKotlinAndroid(this)
            compileOptions.isCoreLibraryDesugaringEnabled = true
            packaging.resources.excludes.add("META-INF/services/reactor.blockhound.integration.BlockHoundIntegration")
            testOptions.targetSdk = BuildConfig.TARGET_SDK
            // Library 不需要 BuildConfig，显式关闭以加快编译
            buildFeatures.buildConfig = false
        }

        dependencies {
            "coreLibraryDesugaring"(catalog.lib("desugar-jdk"))
        }

        configureKotlinAndroidCompiler()
        addTestingDependencies()
    }
}
