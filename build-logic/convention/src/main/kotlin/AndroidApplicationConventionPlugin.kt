import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")

        extensions.configure<ApplicationExtension> {
            configureKotlinAndroid(this)

            defaultConfig {
                targetSdk = BuildConfig.TARGET_SDK
                versionCode = providers.gradleProperty("shenreadVersionCode").get().toInt()
                versionName = providers.gradleProperty("shenreadVersionName").get()

                // 内置支持的语言；由 build-logic 统一管理，避免各模块不一致
                resourceConfigurations += listOf(
                    "en",
                    "zh-rCN",
                    "zh-rTW",
                    "zh-rHK",
                    "ja-rJP",
                    "es-rES",
                    "pt-rBR",
                    "vi",
                )
            }

            buildFeatures {
                buildConfig = true
                compose = false // 由 shenread.android.library.compose / feature 显式开启
            }

            buildTypes {
                debug {
                    applicationIdSuffix = ".debug"
                    isMinifyEnabled = false
                }
                release {
                    isMinifyEnabled = true
                    isShrinkResources = true
                    proguardFiles(
                        getDefaultProguardFile("proguard-android-optimize.txt"),
                        "proguard-rules.pro",
                    )
                }
            }
        }

        configureKotlinAndroidCompiler()
        addTestingDependencies()
    }
}
