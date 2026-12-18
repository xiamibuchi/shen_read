plugins { alias(libs.plugins.shenread.android.feature) }

android { namespace = "io.shenread.feature.settings" }

dependencies {
    implementation(libs.zxing.core)
    implementation(project(":core:lan"))
    implementation(project(":core:datastore"))
    implementation(project(":core:data"))
    implementation(project(":core:contracts"))
}
