plugins {
    alias(libs.plugins.shenread.android.library)
}
android {
    namespace = "io.shenread.core.archive"
    sourceSets.getByName("androidTest").assets.srcDir("src/androidTest/sharedAssets")
}
dependencies {
    implementation(libs.libarchive)
}
