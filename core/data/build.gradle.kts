import io.shenread.buildlogic.PnpmAssetBuild
import java.net.URI

plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
}

val dictionaryMirrorBaseUrl = providers.gradleProperty("shenreadDictionaryMirrorBaseUrl").orElse("").get()
    .trim().trimEnd('/')
if (dictionaryMirrorBaseUrl.isNotEmpty()) {
    val uri = URI(dictionaryMirrorBaseUrl)
    require(
        uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null,
    ) {
        "shenreadDictionaryMirrorBaseUrl must be an HTTPS directory URL"
    }
}

android {
    buildFeatures.buildConfig = true
    sourceSets.getByName("androidTest").assets.srcDir("../archive/src/androidTest/assets")
    sourceSets.getByName("androidTest").assets.srcDir("../archive/src/androidTest/sharedAssets")
    namespace = "io.shenread.core.data"
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }
    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "DICTIONARY_MIRROR_BASE_URL", "\"$dictionaryMirrorBaseUrl\"")
    }
}

val buildWebConsole = tasks.register<PnpmAssetBuild>("buildWebConsole") {
    dependsOn(":installFrontend")
    packageDirectory.set(layout.projectDirectory.dir("web-console"))
    inputs.file(rootProject.file("pnpm-lock.yaml"))
    inputs.files(
        "web-console/package.json",
        "web-console/build.cjs",
        "web-console/ERUDA_LICENSE.txt",
        "web-console/bootstrap.js",
    )
    assetDirectory.set(layout.buildDirectory.dir("generated/consoleAssets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildWebConsole, PnpmAssetBuild::assetDirectory)
}

// 真实站点探针（LiveSourceProbeTest）靠环境变量选语料，
// 但 Gradle 默认不把环境变量算进任务输入 —— 不声明的话换语料后仍会命中缓存，
// 跑出来的还是上一次的结果（踩过一次）。
tasks.withType<Test>().configureEach {
    // 外部书源批量校验会在内存里同时保留多份页面与规则结果。
    maxHeapSize = "2g"
    inputs.property("shenreadCorpus", System.getenv("SHENREAD_CORPUS").orEmpty())
    inputs.property("shenreadSample", System.getenv("SHENREAD_SAMPLE").orEmpty())
    // 外部书源批量校验用同一套环境变量开关；不声明会命中上次的测试缓存。
    inputs.property("sourceCheckInput", System.getenv("SOURCE_CHECK_INPUT").orEmpty())
    inputs.property("sourceCheckStages", System.getenv("SOURCE_CHECK_STAGES").orEmpty())
    inputs.property("sourceCheckLimit", System.getenv("SOURCE_CHECK_LIMIT").orEmpty())
    inputs.property("sourceCheckOutput", System.getenv("SOURCE_CHECK_OUTPUT").orEmpty())
    inputs.property("sourceCheckWorkers", System.getenv("SOURCE_CHECK_WORKERS").orEmpty())
    inputs.property("sourceCheckTimeout", System.getenv("SOURCE_CHECK_TIMEOUT").orEmpty())
    inputs.property("sourceCheckKeywords", System.getenv("SOURCE_CHECK_KEYWORDS").orEmpty())
    inputs.property("sourceCheckResume", System.getenv("SOURCE_CHECK_RESUME").orEmpty())
    inputs.property("sourceCheckStrictJs", System.getenv("SOURCE_CHECK_STRICT_JS").orEmpty())
    inputs.property("sourceCheckTrace", System.getenv("SOURCE_CHECK_TRACE").orEmpty())
    inputs.property("translationLiveBaseUrl", System.getenv("SHENREAD_TRANSLATION_LIVE_BASE_URL").orEmpty())
    inputs.property("translationLiveModel", System.getenv("SHENREAD_TRANSLATION_LIVE_MODEL").orEmpty())
    inputs.property("translationLiveKeyPresent", System.getenv("SHENREAD_TRANSLATION_LIVE_KEY").isNullOrBlank().not())
    if (!System.getenv("SHENREAD_TRANSLATION_LIVE_BASE_URL").isNullOrBlank()) {
        // A live provider can change outside Gradle's inputs; never reuse a cached live result.
        outputs.upToDateWhen { false }
    }
    inputs.property("audioSourceInput", System.getenv("AUDIO_SOURCE_INPUT").orEmpty())
    inputs.property("audioSourceOutput", System.getenv("AUDIO_SOURCE_OUTPUT").orEmpty())
    inputs.property("remainingAudioInput", System.getenv("REMAINING_AUDIO_INPUT").orEmpty())
    inputs.property("remainingAudioOutput", System.getenv("REMAINING_AUDIO_OUTPUT").orEmpty())
    inputs.property("sourceBackupVerify", System.getenv("SOURCE_BACKUP_VERIFY").orEmpty())
}

// JVM probes cannot use Android's asset-backed public suffix list without an application Context.
// Keep the Android client in the APK; use the matching JVM artifact only for local test execution.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("com.squareup.okhttp3:okhttp-android"))
            .using(module("com.squareup.okhttp3:okhttp-jvm:${libs.versions.okhttp.get()}"))
    }
}

dependencies {
    implementation(libs.play.services.auth)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    coreLibraryDesugaring(libs.desugar.jdk)
    api(project(":core:model"))
    api(project(":core:contracts"))
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.datastore.preferences)
    testImplementation("com.squareup.okhttp3:mockwebserver:${libs.versions.okhttp.get()}")
    implementation(libs.androidx.webkit)
    implementation(project(":core:common"))
    implementation(project(":core:epub"))
    implementation(project(":core:pdf"))
    implementation(project(":core:mobi"))
    implementation(project(":core:archive"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(libs.okhttp)
    implementation(project(":core:source-engine"))

    implementation(libs.gson)
    // Source image scripts use Hutool AES/crypto through Rhino reflection, as in legacy Legado.
    implementation(libs.hutool.crypto)
    implementation(libs.bouncycastle)
    implementation(libs.jsoup)
    implementation(libs.juniversalchardet)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.hls)
    implementation(libs.androidx.media3.dash)
}
