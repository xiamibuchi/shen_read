plugins {
    alias(libs.plugins.shenread.android.library.compose)
}
android {
    namespace = "io.shenread.core.epub"
    buildFeatures.buildConfig = true
    defaultConfig.buildConfigField("String", "READIUM_VERSION", "\"${libs.versions.readium.get()}\"")
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}
dependencies {
    androidTestImplementation(project(":core:designsystem"))
    api(project(":core:model"))
    implementation(project(":core:common"))
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.fragment.compose)
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation(libs.readium.shared)
    implementation(libs.readium.streamer)
    implementation(libs.readium.navigator)
    implementation(libs.jsoup)
    coreLibraryDesugaring(libs.desugar.jdk)
}
