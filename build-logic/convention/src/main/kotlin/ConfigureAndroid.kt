import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/**
 * 版本目录访问器。
 *
 * 不使用 `LibrariesForLibs` 生成的类型访问器（在 build-logic 里需要额外 hack 才能生成），
 * 直接用 [VersionCatalog] 的 `findLibrary(...)`，行为一致且无生成代码依赖。
 */
internal val Project.catalog: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.lib(alias: String) = findLibrary(alias).get()

/**
 * 所有 Android 模块共用的编译约定。
 *
 * 注意：AGP 9 移除了 `defaultConfig { }` / `compileOptions { }` / `lint { }` 等
 * Action 重载，只保留同名的属性 getter，因此这里必须用属性访问写法。
 */
internal fun Project.configureKotlinAndroid(extension: CommonExtension) {
    extension.apply {
        compileSdk = BuildConfig.COMPILE_SDK
        compileSdkMinor = BuildConfig.COMPILE_SDK_MINOR

        defaultConfig.minSdk = BuildConfig.MIN_SDK
        defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        compileOptions.sourceCompatibility = JavaVersion.VERSION_25
        compileOptions.targetCompatibility = JavaVersion.VERSION_25

        // 只打包 64 位：arm64-v8a + x86_64
        defaultConfig.ndk.abiFilters.addAll(BuildConfig.SUPPORTED_ABIS)

        packaging.resources.excludes.addAll(
            listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/LICENSE*",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "/META-INF/*.kotlin_module",
            ),
        )

        testOptions.unitTests.isReturnDefaultValues = true

        lint.abortOnError = true
        lint.checkDependencies = true
        lint.disable.add("MissingTranslation")
    }
}

internal fun Project.configureKotlinAndroidCompiler() {
    extensions.configure<KotlinAndroidProjectExtension> {
        jvmToolchain(25)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_25)
            freeCompilerArgs.addAll("-Xjsr305=strict")
        }
    }
}

internal fun Project.configureKotlinJvmCompiler() {
    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(25)
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_25)
            freeCompilerArgs.addAll("-Xjsr305=strict")
        }
    }
}

/** 统一的测试依赖。不引入 project 依赖，避免与 core:common 自身形成环。 */
internal fun Project.addTestingDependencies() {
    dependencies {
        "testImplementation"(catalog.lib("junit"))
        "testImplementation"(catalog.lib("truth"))
        "testImplementation"(catalog.lib("turbine"))
        "testImplementation"(catalog.lib("mockk"))
        "testImplementation"(catalog.lib("kotlinx-coroutines-test"))
        "androidTestImplementation"(catalog.lib("androidx-test-ext-junit"))
        "androidTestImplementation"(catalog.lib("androidx-test-core"))
        "androidTestImplementation"(catalog.lib("androidx-test-runner"))
    }

    // AGP/UTP 在运行器启动失败时可能仍返回成功；用实际 XML 报告守住 CI。
    val connectedResults = layout.buildDirectory.dir("outputs/androidTest-results/connected")
    val deviceTestSources = fileTree("src") {
        include("androidTest*/**/*.kt", "androidTest*/**/*.java")
    }
    tasks.matching { it.name.startsWith("connected") && it.name.endsWith("AndroidTest") }.configureEach {
        val variant = name.removePrefix("connected").removeSuffix("AndroidTest").replaceFirstChar { it.lowercase() }
        inputs.files(deviceTestSources).withPropertyName("deviceTestSources")
        onlyIf("模块包含设备测试源码") { !deviceTestSources.isEmpty }
        doLast {
            val reports = connectedResults.get().dir(variant).asFile.walkTopDown()
                .filter { it.isFile && it.extension == "xml" }.toList()
            check(reports.isNotEmpty()) { "模拟器测试未生成 XML 报告" }
            reports.forEach { report ->
                val document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(report)
                check(document.getElementsByTagName("failure").length == 0 &&
                    document.getElementsByTagName("error").length == 0) { "模拟器测试失败：$report" }
                check(document.getElementsByTagName("testcase").length > 0) { "模拟器测试未执行用例：$report" }
            }
        }
    }
}
