plugins {
    alias(libs.plugins.shenread.android.library.compose)
}

android {
    namespace = "io.shenread.core.designsystem"
}

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.window.layout)
    implementation(libs.androidx.window.core)
}
