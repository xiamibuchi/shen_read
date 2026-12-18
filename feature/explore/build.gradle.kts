plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.explore"
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:datastore"))
}
