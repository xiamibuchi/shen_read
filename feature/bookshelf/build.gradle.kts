plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.bookshelf"
}

dependencies {
    implementation(project(":core:lan"))
    implementation(project(":core:data"))
    implementation(project(":core:datastore"))
    implementation(project(":sync:work"))
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.compose.material.icons.extended)
}
