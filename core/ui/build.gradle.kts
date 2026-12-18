plugins {
    alias(libs.plugins.shenread.android.library.compose)
}

android {
    namespace = "io.shenread.core.ui"
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigationevent.compose)
    api(project(":core:model"))
    implementation(project(":core:comic"))
    implementation(project(":core:contracts"))
    api(project(":core:designsystem"))
    api(project(":core:common"))

    implementation(libs.coil.compose)
    implementation(libs.zoomimage.coil3)
    implementation(libs.coil.network.okhttp)
}
