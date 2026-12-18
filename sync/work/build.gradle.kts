plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
}

android {
    namespace = "io.shenread.sync.work"
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk)
    androidTestImplementation("androidx.work:work-testing:${libs.versions.work.get()}")
    androidTestImplementation(libs.androidx.room.runtime)
    implementation(project(":core:contracts"))
    implementation(project(":core:common"))
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:database"))
    implementation(project(":core:domain"))
    implementation(project(":core:datastore"))
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.hilt.work)
    implementation(libs.timber)
    ksp(libs.hilt.ext.compiler)
}
