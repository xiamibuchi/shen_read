pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 旧项目 fork 的 htmlunit-core-js（Rhino 基座），已随源码一起复制到 third_party
        maven {
            url = uri("$rootDir/third_party/maven")
            content {
                includeModule("org.htmlunit", "htmlunit-core-js")
            }
        }
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("org\\.chromium\\.net.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "shen_view"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

/**
 * 模块清单。新增 feature 时只需在此登记。
 * 依赖方向由 Konsist 架构测试强制约束，见
 * app/src/test/kotlin/io/shenread/architecture/ArchitectureTest.kt
 */
include(":app")

include(":core:model")
include(":core:contracts")
include(":core:common")
include(":core:lan")
include(":core:database")
include(":core:datastore")
include(":core:data")
include(":core:domain")
include(":core:designsystem")
include(":core:ui")
include(":core:editor")
include(":core:epub")
include(":core:pdf")
include(":core:mobi")
include(":core:archive")
include(":core:comic")

include(":feature:bookshelf")
include(":feature:explore")
include(":feature:bookinfo")
include(":feature:reader")
include(":feature:search")
include(":feature:source")
include(":feature:replace")
include(":feature:settings")

include(":sync:work")

// ── 从旧项目复制的源码（保留原包名，保证书源 JS 语义 1:1） ──
include(":legacy:rhino")

// ── 书源解析引擎（重写，不照抄旧实现）──
include(":core:source-engine")

