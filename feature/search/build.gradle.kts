plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.search"
}

dependencies {
    implementation(project(":core:data"))
}
