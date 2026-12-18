import io.shenread.buildlogic.PnpmAssetBuild

plugins {
    alias(libs.plugins.shenread.android.library.compose)
}

android { namespace = "io.shenread.core.editor" }

val buildEditor = tasks.register<PnpmAssetBuild>("buildEditor") {
    dependsOn(":installFrontend")
    packageDirectory.set(layout.projectDirectory.dir("web"))
    inputs.file(rootProject.file("pnpm-lock.yaml"))
    inputs.files("web/package.json", "web/build.mjs")
    inputs.dir("web/src")
    assetDirectory.set(layout.buildDirectory.dir("generated/editorAssets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(buildEditor, PnpmAssetBuild::assetDirectory)
}

dependencies {
    implementation(project(":core:designsystem"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.webkit)
}
