import com.google.protobuf.gradle.id
import com.google.protobuf.gradle.proto
import io.shenread.buildlogic.PnpmAssetBuild

plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
    alias(libs.plugins.protobuf)
}

android {
    namespace = "io.shenread.core.lan"
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
    sourceSets.getByName("main").proto { srcDir(rootProject.file("protocol/lan")) }
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    generateProtoTasks {
        all().configureEach {
            builtins { id("java") { option("lite") } }
        }
    }
}

val buildWeb = tasks.register<PnpmAssetBuild>("buildWeb") {
    dependsOn(":installFrontend")
    packageDirectory.set(rootProject.layout.projectDirectory.dir("web"))
    inputs.file(rootProject.file("pnpm-lock.yaml"))
    buildArguments.set(listOf("--outDir"))
    outputSubdirectory.set("lan-web")
    inputs.files(
        rootProject.file("core/designsystem/src/main/kotlin/io/shenread/core/designsystem/theme/ShenSemanticColors.kt"),
        rootProject.file("core/designsystem/src/main/kotlin/io/shenread/core/designsystem/theme/Type.kt"),
        rootProject.file("core/designsystem/src/main/kotlin/io/shenread/core/designsystem/theme/ShenStyle.kt"),
        rootProject.file("core/designsystem/src/main/kotlin/io/shenread/core/designsystem/component/ShenIcon.kt"),
        rootProject.file("web/theme.mjs"),
    )
    inputs.dir(rootProject.file("web/src"))
    inputs.dir(rootProject.file("web/public"))
    inputs.dir(rootProject.file("protocol/lan"))
    inputs.file(rootProject.file("web/generate-protocol.mjs"))
    inputs.files(
        listOf(
            "index.html",
            "vite.config.ts",
            "vite.frame.config.ts",
            "build.mjs",
            "tsconfig.json",
            "package.json",
        )
            .map { rootProject.file("web/$it") },
    )
    assetDirectory.set(layout.buildDirectory.dir("generated/webAssets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildWeb, PnpmAssetBuild::assetDirectory)
}

dependencies {
    api(project(":core:contracts"))
    implementation(project(":core:common"))
    implementation(project(":core:domain"))
    implementation(project(":core:epub"))
    implementation(libs.gson)
    implementation(libs.protobuf.javalite)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.websockets)
    implementation(libs.jmdns)
    implementation(libs.androidx.core.ktx)
    implementation(libs.okhttp)
}
