plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.replace"
}

dependencies {
    implementation(project(":core:editor"))
    implementation(libs.gson)
    implementation(project(":core:data"))
}
