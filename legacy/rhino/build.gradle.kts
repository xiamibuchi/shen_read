plugins {
    alias(libs.plugins.shenread.android.library)
}

android {
    namespace = "com.script"

    defaultConfig {
        // R8 必须保护引擎的反射访问面，否则 release 包会在运行时崩溃
        consumerProguardFiles("consumer-rules.pro")
    }
}

// 从旧项目 modules/rhino 原样复制的 Rhino JS 引擎。
//
// 保留原包名 com.script.* 与 com.script.rhino.*，**不做任何改写** ——
// 书源里的 @js: 规则、java.* 绑定、ScriptBindings 语义全部依赖这套实现，
// 任何"顺手整理"都可能改变脚本行为。
//
// 唯一改动：依赖改为声明式 maven 坐标（旧项目是 fileTree + 构建期下载）。
dependencies {
    api(libs.htmlunit.core.js)
    // 旧模块原本就依赖 okhttp（带来 okio）与 coroutines，这里保持一致
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.core.ktx)
}
