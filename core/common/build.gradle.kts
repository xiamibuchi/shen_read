plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
}

android {
    namespace = "io.shenread.core.common"
}

dependencies {
    api(libs.kotlinx.coroutines.android)
    // 通用 HTML 实体解码（jsoup 的 HTML5 实体表）
    implementation(libs.jsoup)
    implementation(libs.timber)
}
