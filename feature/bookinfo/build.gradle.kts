plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.bookinfo"
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk)
    androidTestImplementation(project(":core:database"))
    androidTestImplementation(libs.androidx.room.runtime)
    implementation(project(":core:datastore"))
    implementation(project(":core:data"))
    implementation(project(":sync:work"))
    implementation(libs.androidx.work.runtime.ktx)
}
