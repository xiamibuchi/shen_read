plugins {
    alias(libs.plugins.shenread.android.library)
}
android {
    namespace = "io.shenread.core.mobi"
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
}
dependencies {
    implementation(libs.kotlinx.coroutines.android)
}
