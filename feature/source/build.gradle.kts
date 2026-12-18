plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.source"
    packaging.resources.merges += "META-INF/io.netty.versions.properties"
    packaging.resources.excludes += "META-INF/services/reactor.blockhound.integration.BlockHoundIntegration"
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    implementation(project(":core:editor"))
    implementation(libs.coil.compose)
    coreLibraryDesugaring(libs.desugar.jdk)
    implementation(libs.zxing.core)
    implementation(libs.zxing.cpp)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.activity.compose)
    implementation(project(":core:lan"))
    implementation(libs.gson)
    implementation(project(":core:data"))
}
