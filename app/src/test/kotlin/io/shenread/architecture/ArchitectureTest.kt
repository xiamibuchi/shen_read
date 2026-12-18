package io.shenread.architecture

import com.google.common.truth.Truth.assertThat
import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.container.KoScope
import com.lemonappdev.konsist.api.declaration.KoFileDeclaration
import com.lemonappdev.konsist.api.verify.assertFalse
import com.lemonappdev.konsist.api.verify.assertTrue
import org.junit.Test
import java.io.File

/**
 * 架构防腐测试（Konsist 1.x）。
 *
 * 这是三套质量工具里唯一能约束「架构」的那一层：
 * - ktlint 管排版
 * - detekt 管单个文件的复杂度
 * - Konsist 管模块之间、层与层之间的依赖方向
 *
 * 旧项目最大的问题是 49 个 ViewModel / 23 个 Activity 直接调 `appDb.xxxDao`，
 * 且没有任何机制阻止它继续发生。下面的规则就是把「正在往 Repository 演进」这件事
 * 固化成会失败的测试，否则重构三个月后一定退回原样。
 *
 * 只检查 settings.gradle.kts 登记的模块，避免临时快照和独立实验影响架构规则。
 */
class ArchitectureTest {

    private val scope: KoScope = Konsist.scopeFromProject()
    private val projectRoot = generateSequence(File(requireNotNull(System.getProperty("user.dir")))) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }
    private val modules = Regex("""(?m)^\s*include\("(:[^"]+)"\)""")
        .findAll(File(projectRoot, "settings.gradle.kts").readText())
        .map { it.groupValues[1].removePrefix(":").replace(':', '/') }.toSet()

    /** 归一化为 `模块路径/src/源码集/...`，如 `feature/bookshelf/src/main/kotlin/...`。 */
    private fun KoFileDeclaration.normalizedPath(): String = path.replace('\\', '/')

    /**
     * 取模块路径前缀，如 `core/model`、`feature/bookshelf`、`app`。
     *
     * Konsist 的 `path` 是绝对路径（含盘符），需要先裁掉项目根目录再定位 `/src/`。
     */
    private fun KoFileDeclaration.moduleOf(): String = moduleOfPath(normalizedPath())

    private fun moduleOfPath(path: String): String {
        val normalized = path.replace('\\', '/')
        val relative = normalized.removePrefix(projectRoot.invariantSeparatorsPath + "/")
        val sourceSetIndex = relative.indexOf("/src/")
        return if (sourceSetIndex > 0) relative.substring(0, sourceSetIndex) else relative
    }

    private fun KoFileDeclaration.isProduction(): Boolean =
        moduleOf() in modules && normalizedPath().contains("/src/main/")

    /**
     * 生产代码，但排除 legacy:*。
     *
     * legacy 包含书源脚本运行时，由下面的边界规则单独约束。
     */
    private fun productionFiles() = scope.files.filter {
        it.isProduction() && !it.moduleOf().startsWith("legacy/")
    }

    @Test
    fun `application inputs use design system components`() {
        val rawInputs = Regex(
            """\b(?:androidx\.compose\.foundation\.text\.BasicTextField|""" +
                """androidx\.compose\.material3\.(?:TextField|OutlinedTextField))\b""",
        )
        val materialWildcard = Regex("""(?m)^import androidx\.compose\.material3\.\*""")
        val foundationWildcard = Regex("""(?m)^import androidx\.compose\.foundation\.text\.\*""")
        val violations = productionFiles()
            .filter { it.moduleOf() != "core/designsystem" }
            .filter { file ->
                val source = file.text
                val rawWildcardInput = (
                    materialWildcard.containsMatchIn(source) &&
                        listOf("TextField", "OutlinedTextField").any { name ->
                            Regex("""\b$name\s*\(""").containsMatchIn(source) &&
                                !source.contains("import io.shenread.core.designsystem.component.$name")
                        }
                    ) || (
                    foundationWildcard.containsMatchIn(source) &&
                        Regex("""\bBasicTextField\s*\(""").containsMatchIn(source)
                    )
                rawInputs.containsMatchIn(source) || rawWildcardInput
            }
        assertThat(violations.map { it.normalizedPath() }).isEmpty()
    }

    @Test
    fun `common controls use design system components`() {
        val names = listOf(
            "Button", "OutlinedButton", "FilledTonalButton", "TextButton", "DropdownMenu",
            "Checkbox", "RadioButton", "Switch", "Slider",
            "AlertDialog", "DropdownMenuItem", "Icon", "IconButton",
            "LinearProgressIndicator", "CircularProgressIndicator",
        )
        val wildcard = Regex("""(?m)^import androidx\.compose\.material3\.\*""")
        // The PDF adapter owns its loading and retry UI and has no design system dependency.
        val pdfRenderer = "core/pdf/src/main/kotlin/io/shenread/core/pdf/PdfPageSurface.kt"
        val pdfControls = setOf("TextButton", "CircularProgressIndicator")
        val explicitMaterial = names.associateWith { name ->
            Regex("""\bandroidx\.compose\.material3\.$name\b""")
        }
        val calls = names.associateWith { name -> Regex("""\b$name\s*\(""") }
        val shenImports = names.associateWith { name ->
            Regex("""(?m)^import io\.shenread\.core\.designsystem\.component\.$name\s*$""")
        }
        val violations = productionFiles()
            .filter { it.moduleOf() != "core/designsystem" }
            .filter { file ->
                val source = file.text
                val relative = file.normalizedPath().removePrefix(projectRoot.invariantSeparatorsPath + "/")
                val hasWildcard = wildcard.containsMatchIn(source)
                names.any { name ->
                    if (relative == pdfRenderer && name in pdfControls) return@any false
                    val usesWildcard = hasWildcard && calls.getValue(name).containsMatchIn(source) &&
                        !shenImports.getValue(name).containsMatchIn(source)
                    usesWildcard || explicitMaterial.getValue(name).containsMatchIn(source)
                }
            }
        assertThat(violations.map { it.normalizedPath() }).isEmpty()
    }

    @Test
    fun `Readium types stay inside the EPUB adapter`() {
        productionFiles().filter { it.moduleOf() != "core/epub" }.assertFalse { file ->
            file.imports.any { it.name.startsWith("org.readium.") }
        }
    }

    @Test
    fun `PDF renderer and text engine types stay inside the PDF adapter`() {
        productionFiles().filter { it.moduleOf() != "core/pdf" }.assertFalse { file ->
            file.imports.any {
                it.name.startsWith("android.graphics.pdf.") || it.name.startsWith("io.legere.pdfiumandroid.")
            }
        }
    }

    @Test
    fun `native archive types stay inside the archive adapter`() {
        productionFiles().filter { it.moduleOf() != "core/archive" }.assertFalse { file ->
            file.imports.any { it.name.startsWith("me.zhanghai.android.libarchive.") }
        }
    }

    // ────────────────────────────────────────────────────────────
    // 模块依赖方向
    // ────────────────────────────────────────────────────────────

    @Test fun bundledMobiParserMatchesPinnedSourceAndIncludesLicense() {
        val file = File(projectRoot, "core/mobi/src/main/assets/mobi/vendor/mobi.js")
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertThat(hash).isEqualTo("6e0f26666ea81b0bd3291276750ea430215091ff8e64b095df35d6605339a9da")
        assertThat(File(file.parentFile, "LICENSE").readText()).contains("MIT License")
    }

    @Test
    fun `core modules must not depend on feature or app modules`() {
        productionFiles()
            .filter { it.moduleOf().startsWith("core/") }
            .assertFalse { file ->
                file.imports.any { import ->
                    import.name.startsWith("io.shenread.feature.") ||
                        import.name.startsWith("io.shenread.app.")
                }
            }
    }

    @Test
    fun `feature modules must not depend on each other`() {
        val featureModules = File(projectRoot, "feature").listFiles().orEmpty()
            .filter { File(it, "build.gradle.kts").isFile }.map { it.name }

        productionFiles()
            .filter { file ->
                featureModules.any { file.moduleOf() == "feature/$it" }
            }
            .assertFalse { file ->
                // 排除自身模块：feature 内部 import 自己的包是正常的
                val ownModule = file.moduleOf().substringAfter("feature/")
                featureModules
                    .filter { it != ownModule }
                    .any { target ->
                        file.imports.any { import ->
                            import.name.startsWith("io.shenread.feature.$target.")
                        }
                    }
            }
    }

    @Test
    fun `no module depends on the app module`() {
        productionFiles()
            .filter { it.moduleOf() != "app" }
            .assertFalse { file ->
                file.imports.any { it.name.startsWith("io.shenread.app.") }
            }
    }

    /**
     * core:model 必须是零依赖的叶子模块。
     *
     * 一旦它依赖了 data / database，所有模块都会被间接拉上 Android 依赖，
     * 纯 JVM 单测就无法再秒级运行。
     */
    @Test
    fun `core model has no android or project layer dependencies`() {
        productionFiles()
            .filter { it.moduleOf() == "core/model" }
            .assertFalse { file ->
                file.imports.any { import ->
                    import.name.startsWith("android.") ||
                        import.name.startsWith("androidx.") ||
                        import.name.startsWith("io.shenread.core.data.") ||
                        import.name.startsWith("io.shenread.core.database.") ||
                        import.name.startsWith("io.shenread.core.network.")
                }
            }
    }

    // ────────────────────────────────────────────────────────────
    // 分层约束
    // ────────────────────────────────────────────────────────────

    /** ViewModel 不得绕过 Repository 直接访问数据源。 */
    @Test
    fun `view models must not access dao or database directly`() {
        scope.classes()
            .filter { it.hasNameEndingWith("ViewModel") && it.containingFile.isProduction() }
            .assertFalse { klass ->
                // imports 挂在文件上，不在类声明上
                klass.containingFile.imports.any { import ->
                    import.name.contains(".dao.") ||
                        import.name.contains(".database.") ||
                        import.name.contains(".entity.")
                }
            }
    }

    /** Composable 不得出现在数据层与领域层。 */
    @Test
    fun `composables must stay in ui layers`() {
        productionFiles()
            .filter { file ->
                val module = file.moduleOf()
                module == "core/data" ||
                    module == "core/domain" ||
                    module == "core/database"
            }
            .assertFalse { file ->
                file.functions().any { function ->
                    function.hasAnnotationWithName("Composable")
                }
            }
    }

    // ────────────────────────────────────────────────────────────
    // 命名约定
    // ────────────────────────────────────────────────────────────

    @Test
    fun `repository implementations live in data repository package`() {
        scope.classes()
            .filter { it.hasNameEndingWith("Repository") && it.containingFile.isProduction() }
            .assertTrue { klass ->
                klass.packagee?.name?.let { it.contains("data.repository") || it.contains("data.sync") } ?: false
            }
    }

    /**
     * UseCase 必须在 domain 层。
     *
     * 不强制 `domain.usecase` 单一包：按子领域拆包（如 `domain.localbook`）
     * 比把所有用例堆在一个包里更清晰，只要不越出 domain 即可。
     */
    @Test
    fun `use cases live in the domain layer`() {
        scope.classes()
            .filter { it.hasNameEndingWith("UseCase") && it.containingFile.isProduction() }
            .assertTrue { klass ->
                klass.packagee?.name?.contains(".domain.") ?: false
            }
    }

    // ────────────────────────────────────────────────────────────
    // 协程约定（与 code-review-skill kotlin.md 对齐）
    // ────────────────────────────────────────────────────────────

    @Test
    fun `GlobalScope is forbidden in production code`() {
        productionFiles().assertFalse { file ->
            file.imports.any { it.name == "kotlinx.coroutines.GlobalScope" } ||
                file.text.contains("GlobalScope.launch") ||
                file.text.contains("GlobalScope.async")
        }
    }

    // ────────────────────────────────────────────────────────────
    // legacy 边界：复制的书源引擎只允许 core:data 引用
    // ────────────────────────────────────────────────────────────

    /**
     * 允许引用 `legacy:rhino` 的模块。
     *
     * `core:source-engine` 是 Rhino 的包装层（`js/JsRuntime`），
     * `core:data` 是引擎的使用方 —— 除这两个之外任何模块都不该直接碰 `com.script.*`。
     */
    @Test
    fun `only the engine and data layers may depend on the copied Rhino runtime`() {
        val allowed = setOf("core/source-engine", "core/data")

        productionFiles()
            .filter { it.moduleOf() !in allowed }
            .assertFalse { file ->
                file.imports.any { import ->
                    // legacy:rhino 的原包名是 com.script.*，legacy:engine 是 io.shenread.app.*
                    import.name.startsWith("com.script.") &&
                        import.name.contains("rhino")
                }
            }
    }

    /**
     * 引擎不得反向依赖上层。
     *
     * core:source-engine 依赖共享模型、基础工具、OkHttp 与 legacy:rhino，
     * 不认识 UI、不认识数据库、不认识 feature —— 否则又会重演旧项目
     * 「JsExtensions 直接 import 三个 Activity」的纠缠。
     */
    @Test
    fun `source engine must not depend on ui database or features`() {
        productionFiles()
            .filter { it.moduleOf() == "core/source-engine" }
            .assertFalse { file ->
                file.imports.any { import ->
                    import.name.startsWith("io.shenread.feature.") ||
                        import.name.startsWith("io.shenread.app.") ||
                        import.name.contains(".database.") ||
                        import.name.startsWith("androidx.compose.") ||
                        import.name.startsWith("android.app.")
                }
            }
    }

    // ────────────────────────────────────────────────────────────
    // 自检：确认扫描确实覆盖到了代码，避免规则因路径不匹配而空跑
    // ────────────────────────────────────────────────────────────

    @Test
    fun `domain depends only on contracts and shared models`() {
        productionFiles().filter { it.moduleOf() == "core/domain" }.assertFalse { file ->
            file.imports.any { it.name.startsWith("io.shenread.core.data.") }
        }
    }

    @Test
    fun `gradle project dependencies respect module boundaries`() {
        val scripts = modules.map { File(projectRoot, "$it/build.gradle.kts") }
        assertThat(scripts.filterNot { it.isFile }).isEmpty()
        assertThat(scripts.size).isGreaterThan(15)
        scripts.forEach { script ->
            val module = requireNotNull(script.parentFile).relativeTo(projectRoot).invariantSeparatorsPath
            val targets = script.readLines().filter { !it.trimStart().startsWith("//") }
                .filter { it.contains("project(\":") }
                .map { it.substringAfter("project(\":").substringBefore("\"").replace(':', '/') }
            targets.forEach { target ->
                check(target != "app") { "$module depends on app" }
                check(!module.startsWith("core/") || !target.startsWith("feature/"))
                check(!module.startsWith("feature/") || !target.startsWith("feature/"))
                check(module != "core/model") { "model must remain a leaf" }
                check(module != "core/domain" || target in setOf("core/model", "core/common", "core/contracts"))
            }
        }
    }

    @Test
    fun `temporary snapshots are not project modules`() {
        assertThat(moduleOfPath("${projectRoot.invariantSeparatorsPath}/core/data/src/main/kotlin/Example.kt"))
            .isEqualTo("core/data")
        listOf("tmp", "backup", "experiments", "third_party", "app/build").forEach { directory ->
            val path = "${projectRoot.invariantSeparatorsPath}/$directory/core/data/src/main/kotlin/Example.kt"
            assertThat(modules).doesNotContain(moduleOfPath(path))
        }
    }

    @Test
    fun `konsist actually scans the production sources`() {
        val files = productionFiles()
        assertThat(files.size).isGreaterThan(15)
        assertThat(files.map { it.moduleOf() }.toSet())
            .containsAtLeast("core/model", "core/data", "core/domain", "feature/bookshelf", "app")
    }

    /** The test Application has its own component and can hide missing production KSP outputs. */
    @Test
    fun `production hilt component registers every annotated viewmodel`() {
        val variant = io.shenread.app.BuildConfig.BUILD_TYPE
        val component = File(
            projectRoot,
            "app/build/generated/hilt/component_trees/$variant/" +
                "io/shenread/app/ShenReadApplication_ComponentTreeDeps.java",
        ).readText()
        val viewModels = scope.classes().filter {
            it.containingFile.isProduction() && it.hasAnnotationWithName("HiltViewModel")
        }
        assertThat(viewModels).isNotEmpty()
        viewModels.forEach { model ->
            val key = (requireNotNull(model.packagee).name + "." + model.name).replace('.', '_')
            assertThat(component).contains("_${key}_HiltModules_KeyModule.class")
            assertThat(component).contains("_${key}_HiltModules_BindsModule.class")
        }
    }
}
