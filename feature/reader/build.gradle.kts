plugins {
    alias(libs.plugins.shenread.android.feature)
}

android {
    namespace = "io.shenread.feature.reader"
    sourceSets.getByName("androidTest").assets.srcDir("../../app/src/androidTest/assets")
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk)
    androidTestImplementation(libs.androidx.test.espresso)
    androidTestImplementation(libs.truth)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation("io.mockk:mockk-android:${libs.versions.mockk.get()}")
    implementation(project(":core:data"))
    implementation(project(":core:comic"))
    implementation(project(":core:lan"))
    implementation(project(":core:datastore"))
    implementation(project(":sync:work"))
    implementation(libs.androidx.work.runtime.ktx)
    implementation(project(":core:epub"))
    implementation(project(":core:pdf"))
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.hls)
    implementation(libs.androidx.media3.dash)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)
    // 阅读器核心是自绘 View（分页排版 / 翻页触摸），保留 View 体系，
    // 由 Compose 通过 AndroidView 包裹。不做 Compose 重写，避免排版精度回归。
}
