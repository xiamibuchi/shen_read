plugins {
    `kotlin-dsl`
}

group = "io.shenread.buildlogic"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

kotlin {
    jvmToolchain(25)
}

dependencies {
    // 只保留真正需要引用类型的两个：AGP 的 DSL 与 Kotlin 的 DSL。
    // KSP / Room / Hilt / Compose 编译器插件一律通过 pluginManager.apply("id") 字符串应用，
    // 避免把它们的 jar 拉进编译类路径造成 Kotlin 元数据版本冲突。
    compileOnly(libs.android.gradlePlugin)
    compileOnly(libs.kotlin.gradlePlugin)
}

gradlePlugin {
    plugins {
        register("androidApplication") {
            id = "shenread.android.application"
            implementationClass = "AndroidApplicationConventionPlugin"
        }
        register("androidLibrary") {
            id = "shenread.android.library"
            implementationClass = "AndroidLibraryConventionPlugin"
        }
        register("androidLibraryCompose") {
            id = "shenread.android.library.compose"
            implementationClass = "AndroidLibraryComposeConventionPlugin"
        }
        register("androidFeature") {
            id = "shenread.android.feature"
            implementationClass = "AndroidFeatureConventionPlugin"
        }
        register("androidHilt") {
            id = "shenread.android.hilt"
            implementationClass = "AndroidHiltConventionPlugin"
        }
        register("androidRoom") {
            id = "shenread.android.room"
            implementationClass = "AndroidRoomConventionPlugin"
        }
        register("jvmLibrary") {
            id = "shenread.jvm.library"
            implementationClass = "JvmLibraryConventionPlugin"
        }
    }
}
