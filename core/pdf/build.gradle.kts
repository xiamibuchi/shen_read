plugins {
    alias(libs.plugins.shenread.android.library.compose)
}
android {
    namespace = "io.shenread.core.pdf"
}
dependencies {
    api(project(":core:model"))
    implementation(project(":core:common"))
}
