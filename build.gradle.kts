plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.spotless) apply false
}

// 在 subprojects{} 内通过 catalog accessor 取值会有作用域问题，先在此捕获。
val ktlintVersion = libs.versions.ktlint.get()

val corepackCommand = providers.environmentVariable("SHENREAD_COREPACK")
    .orElse(if (System.getProperty("os.name").startsWith("Windows")) "corepack.cmd" else "corepack")
val frontendPackages = listOf("web", "core/editor/web", "core/data/web-console")

tasks.register<Exec>("installFrontend") {
    workingDir(layout.projectDirectory.asFile)
    commandLine(corepackCommand.get(), "pnpm", "install", "--frozen-lockfile")
    inputs.property("corepackCommand", corepackCommand)
    inputs.files("package.json", "pnpm-workspace.yaml", "pnpm-lock.yaml")
    inputs.files(frontendPackages.map { "$it/package.json" })
    outputs.dirs(frontendPackages.map { "$it/node_modules" } + "node_modules")
}

fun Configuration.isLockedClasspath(): Boolean =
    isCanBeResolved && (name.endsWith("CompileClasspath", ignoreCase = true) ||
        name.endsWith("RuntimeClasspath", ignoreCase = true))

subprojects {
    configurations.configureEach {
        if (isLockedClasspath()) resolutionStrategy.activateDependencyLocking()
    }
    tasks.register("resolveLockedDependencies") {
        notCompatibleWithConfigurationCache("Dependency lock updates resolve project configurations")
        doLast {
            check(gradle.startParameter.isWriteDependencyLocks) { "Run with --write-locks" }
            configurations.filter { it.isLockedClasspath() }.forEach { configuration ->
                val failures = configuration.incoming.resolutionResult.allDependencies
                    .filterIsInstance<org.gradle.api.artifacts.result.UnresolvedDependencyResult>()
                check(failures.isEmpty()) {
                    "${project.path}:${configuration.name}: ${failures.joinToString { it.failure.message.orEmpty() }}"
                }
            }
        }
    }
}

/**
 * ─────────────────────────────────────────────────────────────
 * 质量工具之一：ktlint（经 Spotless）—— 只负责排版
 * ─────────────────────────────────────────────────────────────
 * 自动修复：./gradlew spotlessApply
 * CI 校验：./gradlew spotlessCheck
 *
 * 刻意不启用 detekt 的 formatting 规则集，避免同一违规出两份报告。
 */
subprojects {
    // legacy:* 的门禁在根项目统一配置（见文件末尾），这里跳过避免重复注册
    if (path.startsWith(":legacy")) return@subprojects

    pluginManager.apply("com.diffplug.spotless")

    extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        // 强制 LF：默认会跟随 Windows 平台用 CRLF，导致 git 上出现整文件 diff
        lineEndings = com.diffplug.spotless.LineEnding.UNIX

        kotlin {
            target("src/**/*.kt")
            targetExclude("**/build/**")
            ktlint(ktlintVersion).editorConfigOverride(
                mapOf(
                    "ktlint_code_style" to "android_studio",
                    "max_line_length" to "120",
                    "ij_kotlin_allow_trailing_comma" to "true",
                    "ij_kotlin_allow_trailing_comma_on_call_site" to "true",
                    // 书源解析引擎从旧项目搬运，通配符 import 大量存在，暂不阻断
                    "ktlint_standard_no-wildcard-imports" to "disabled",
                    "ktlint_function_naming_ignore_when_annotated_with" to "Composable",
                ),
            )
        }
        kotlinGradle {
            target("*.gradle.kts")
            ktlint(ktlintVersion)
        }
    }
}

/**
 * ─────────────────────────────────────────────────────────────
 * 质量工具之二：detekt —— 只负责语义分析（复杂度/长方法/大类等）
 * ─────────────────────────────────────────────────────────────
 * 生成 baseline（每个模块一个 detekt-baseline.xml，冻结存量）：./gradlew detektBaseline
 * CI 校验：./gradlew detekt
 */
subprojects {
    if (path.startsWith(":legacy")) return@subprojects

    pluginManager.apply("dev.detekt")

    extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
        buildUponDefaultConfig = true
        allRules = false
        parallel = true
        config.setFrom(rootProject.file("config/detekt/detekt.yml"))
        // 每个模块各自一份 baseline，避免多模块共用同一文件时互相覆盖。
        baseline = layout.projectDirectory.file("detekt-baseline.xml")
    }

    tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
        exclude("**/build/**", "**/resources/**")
        jvmTarget = "21"
        reports {
            html.required.set(true)
            sarif.required.set(true)
        }
    }
}

// clean 由 base 插件提供（应用 spotless 时引入），无需自定义


// ══════════════════════════════════════════════════════════════
// legacy:* 的质量门禁（统一在根项目配置）
// ══════════════════════════════════════════════════════════════
//
// 两个工具的策略不同：
// - ktlint：**可以**直接纳管。排版规则不改语义，一次性 spotlessApply 即可收敛
// - detekt：**必须用 baseline**。5.6 万行存量代码会产生上千条违规，
//   不冻结的话门禁第一天就会被人关掉

apply(plugin = "com.diffplug.spotless")

// 根项目的 spotless 只作用于 legacy/（新写的代码在各模块里配）。
// 因此这里可以整体放宽 legacy 专属的两条规则，不影响主代码。
extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
    lineEndings = com.diffplug.spotless.LineEnding.UNIX

    kotlin {
        target("legacy/**/*.kt")
        targetExclude("**/build/**")
        ktlint(ktlintVersion).editorConfigOverride(
            mapOf(
                "ktlint_code_style" to "android_studio",
                "max_line_length" to "120",
                "ij_kotlin_allow_trailing_comma" to "true",
                "ij_kotlin_allow_trailing_comma_on_call_site" to "true",
                "ktlint_function_naming_ignore_when_annotated_with" to "Composable",
                // 修它必须重命名标识符。legacy 里的 const/var 会被书源 JS 通过
                // java.* 绑定反射访问，改名等于改脚本 API —— 属语义变更，不是格式化。
                "ktlint_standard_property-naming" to "disabled",
                // 旧代码含大量中文长串（书源正则、提示语），折行破坏可读性，
                // 且 ktlint 无法自动折行。新建代码仍遵守 120 列。
                "ktlint_standard_max-line-length" to "disabled",
                // 旧项目用「参数行尾注释」记录 data class 字段含义（BookSource 有 27 个字段，
                // 共 127 处）。改成上方注释会让实体类行数翻倍、反而更难读。
                "ktlint_standard_value-parameter-comment" to "disabled",
            ),
        )
    }
}

// ── 根项目的 detekt：专门覆盖 legacy 源码 ─────────────────────────
//
// 为什么用 baseline 而不是放宽规则：
// 5.6 万行存量代码会产生上千条违规。全部放宽等于没有门禁；
// 全部修掉不现实且改动风险高。baseline 把「已有的」冻结，
// 之后**只有新增违规会让构建失败** —— 这才是存量代码接入静态分析的正确姿势。
//
// 重新生成：./gradlew detektBaseline
apply(plugin = "dev.detekt")

extensions.configure<dev.detekt.gradle.extensions.DetektExtension> {
    buildUponDefaultConfig = true
    allRules = false
    parallel = true
    config.setFrom(file("config/detekt/detekt.yml"))
    baseline = file("config/detekt/legacy-baseline.xml")
    source.setFrom(files("legacy/rhino/src"))
}

tasks.withType<dev.detekt.gradle.Detekt>().configureEach {
    exclude("**/build/**", "**/resources/**")
    jvmTarget = "21"
    reports {
        html.required.set(true)
        sarif.required.set(true)
    }
}
