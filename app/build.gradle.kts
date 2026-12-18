import java.util.Properties

plugins {
    alias(libs.plugins.shenread.android.application)
    alias(libs.plugins.shenread.android.hilt)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * 签名口令放在 `local.properties`（已在 .gitignore 中排除），不入库。
 *
 * 缺失时不报错而是跳过签名：CI 上通常没有 keystore，
 * 让 release 构建继续跑通（产出 unsigned APK），比直接失败更有用。
 */
val keystoreProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use(::load)
}

val releaseKeystore = keystoreProps.getProperty("RELEASE_STORE_FILE")
    ?.takeIf { it.isNotBlank() }
    ?.let { rootProject.file(it) }
    ?.takeIf { it.exists() }

android {
    sourceSets.getByName("androidTest").assets.srcDir("../core/archive/src/androidTest/sharedAssets")
    // Opt-in device verification uses the release optimizer without touching the user's installed app.
    val engineReleaseProbe = providers.gradleProperty("engineReleaseProbe").orNull == "true"
    if (engineReleaseProbe) testBuildType = "release"
    packaging.resources.excludes += "META-INF/services/reactor.blockhound.integration.BlockHoundIntegration"
    compileOptions { isCoreLibraryDesugaringEnabled = true }
    namespace = "io.shenread.app"

    defaultConfig {
        applicationId = "io.shenread.app"
        buildConfigField(
            "String",
            "ONEDRIVE_CLIENT_ID",
            "\"" +
                keystoreProps.getProperty("ONEDRIVE_CLIENT_ID", "").replace("\"", "").replace("\\", "") + "\"",
        )
        buildConfigField(
            "String",
            "DROPBOX_APP_KEY",
            "\"" +
                keystoreProps.getProperty("DROPBOX_APP_KEY", "").replace("\"", "").replace("\\", "") + "\"",
        )
        testInstrumentationRunner = "io.shenread.app.HiltTestRunner"
    }

    if (providers.gradleProperty("splitAbis").orNull == "true") {
        defaultConfig.ndk.abiFilters.clear()
        packaging.jniLibs.excludes.addAll(listOf("**/armeabi-v7a/*.so", "**/x86/*.so"))
        splits.abi {
            isEnable = true
            reset()
            include(*BuildConfig.SUPPORTED_ABIS.toTypedArray())
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = keystoreProps.getProperty("RELEASE_STORE_PASSWORD")
                keyAlias = keystoreProps.getProperty("RELEASE_KEY_ALIAS")
                keyPassword = keystoreProps.getProperty("RELEASE_KEY_PASSWORD")

                // 三个方案显式声明，避免依赖 AGP 默认值（不同版本会变）。
                //
                // 实测 AGP 9.5：v3 会**取代** v2 而不是叠加 ——
                // 同时设 v2=true 与 v3=true 时，产物里只有 v3 块。
                // 既然 minSdk 31（Android 12），v3（API 28+）已完全覆盖 v1/v2 的作用，
                // 且额外支持密钥轮换，因此只留 v3。
                //    v1 — 只对 API < 24 有意义，关
                //    v2 — 能力被 v3 包含，关（留着也不会被写进 APK）
                //    v3 — API 28+，支持密钥轮换
                enableV1Signing = false
                enableV2Signing = false
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            // 其余 release 配置（R8、资源裁剪）在 build-logic 的约定插件里
            signingConfig = signingConfigs.findByName("release")
            if (engineReleaseProbe) {
                applicationIdSuffix = ".engineaudit"
                signingConfig = signingConfigs.getByName("debug")
                proguardFiles("engine-probe-app-rules.pro")
                testProguardFiles("engine-probe-test-rules.pro")
            }
        }
    }

    buildFeatures {
        compose = true
    }
}

if (releaseKeystore == null && providers.gradleProperty("engineReleaseProbe").orNull != "true") {
    logger.warn(
        "⚠️  未找到 release keystore（local.properties 的 RELEASE_STORE_FILE）。" +
            " release 构建将产出未签名 APK，无法安装。",
    )
}

abstract class PrepareBundledSources : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val assetDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val destination = assetDirectory.file("sources/bundled-sources.json").get().asFile
        check(destination.parentFile.mkdirs() || destination.parentFile.isDirectory)
        sourceFile.get().asFile.copyTo(destination, overwrite = true)
    }
}

// Opt-in packaging keeps personal source backups out of normal builds and the source tree.
providers.gradleProperty("bundledSourcesFile").orNull?.let { sourcePath ->
    val sourceFile = rootProject.file(sourcePath)
    require(sourceFile.isFile) { "内置书源文件不存在：$sourcePath" }
    val bundledSources = tasks.register<PrepareBundledSources>("prepareBundledSources") {
        this.sourceFile.set(sourceFile)
        assetDirectory.set(layout.buildDirectory.dir("generated/bundledSources"))
    }
    androidComponents.onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(bundledSources, PrepareBundledSources::assetDirectory)
    }
}

dependencies {
    implementation(libs.play.services.auth)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.biometric)
    coreLibraryDesugaring(libs.desugar.jdk)
    androidTestImplementation("com.google.dagger:hilt-android-testing:${libs.versions.hilt.get()}")
    kspAndroidTest(libs.hilt.compiler)
    androidTestImplementation(libs.androidx.media3.exoplayer)
    androidTestImplementation(libs.androidx.room.runtime)
    androidTestImplementation(project(":core:comic"))
    androidTestImplementation(project(":core:database"))
    androidTestImplementation(libs.androidx.work.runtime.ktx)
    androidTestImplementation(project(":core:datastore"))
    androidTestImplementation(project(":core:epub"))
    androidTestImplementation(project(":core:editor"))
    androidTestImplementation(project(":core:source-engine"))
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    // feature
    implementation(project(":feature:bookshelf"))
    implementation(project(":feature:explore"))
    implementation(project(":feature:bookinfo"))
    implementation(project(":feature:reader"))
    implementation(project(":feature:search"))
    implementation(project(":feature:source"))
    implementation(project(":feature:replace"))
    implementation(project(":feature:settings"))

    // core
    implementation(project(":core:lan"))
    androidTestImplementation(libs.okhttp)
    implementation(project(":core:ui"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:datastore"))
    implementation(project(":core:domain"))
    implementation(project(":core:data"))
    implementation(libs.okhttp)
    implementation(project(":core:common"))

    // sync
    implementation(project(":sync:work"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.hilt.lifecycle.viewmodel.compose)
    implementation(libs.timber)
    implementation(libs.coil.compose)

    ksp(libs.hilt.ext.compiler)
    implementation(libs.hilt.work)

    // 架构防腐测试：三套质量工具中的第三套
    testImplementation(libs.konsist)
}
