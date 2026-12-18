plugins {
    alias(libs.plugins.shenread.android.library)
    alias(libs.plugins.shenread.android.hilt)
}

android {
    namespace = "io.shenread.engine"
}

// 书源解析引擎：与旧项目 model/analyzeRule **语义 1:1，实现重写**。
//
// 为什么不照抄（实测数据）：
//   analyzeRule 包 5,135 行，其余 41,114 行是旧 app 的依赖闭包（entities/dao/utils）——
//   那些在新架构里已有等价物（core:model / core:database / OkHttp）。
//   照抄等于把旧 app 重新搬回来，还会拖进 UI 与 Service。
//
// 兼容性锚点不是「代码长什么样」，而是「相同输入 -> 相同输出」，
// 由固定兼容性夹具回归；预期输出在删除旧参考实现前经差分验证。
dependencies {
    // JS 运行时：干净隔离的 Rhino，直接复用，无需重写
    api(project(":legacy:rhino"))

    implementation(project(":core:model"))
    implementation(project(":core:common"))

    implementation(libs.jsoup)
    implementation(libs.jsoup.xpath)
    implementation(libs.json.path)
    implementation(libs.gson)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
}
