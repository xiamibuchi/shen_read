import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/**
 * 纯 Kotlin JVM 模块约定（core:model 使用）。
 *
 * core:model 必须是零 Android 依赖的叶子模块，才能被任何模块安全引用，
 * 也才能在纯 JVM 测试里秒级验证。Konsist 会强制检查这条规则。
 */
class JvmLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")

        configureKotlinJvmCompiler()

        dependencies {
            "implementation"(catalog.lib("kotlinx-coroutines-core"))
            "implementation"(catalog.lib("kotlinx-serialization-json"))
            "testImplementation"(catalog.lib("junit"))
            "testImplementation"(catalog.lib("truth"))
            "testImplementation"(catalog.lib("turbine"))
            "testImplementation"(catalog.lib("kotlinx-coroutines-test"))
        }
    }
}
