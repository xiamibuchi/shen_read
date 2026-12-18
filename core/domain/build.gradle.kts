plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
}

android {
    namespace = "io.shenread.core.domain"
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:contracts"))
    implementation(project(":core:common"))
    implementation(libs.gson)
    implementation(libs.timber)
}
