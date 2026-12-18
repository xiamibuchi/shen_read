package io.shenread.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import javax.inject.Inject

@DisableCachingByDefault(because = "The asset build uses the local Node installation")
abstract class PnpmAssetBuild @Inject constructor(providers: ProviderFactory) : DefaultTask() {
    @get:Inject
    protected abstract val execOperations: ExecOperations

    @get:Internal
    abstract val packageDirectory: DirectoryProperty

    @get:Input
    abstract val corepackCommand: Property<String>

    @get:Input
    abstract val buildArguments: ListProperty<String>

    @get:Input
    @get:Optional
    abstract val outputSubdirectory: Property<String>

    @get:OutputDirectory
    abstract val assetDirectory: DirectoryProperty

    init {
        corepackCommand.convention(
            providers.environmentVariable("SHENREAD_COREPACK")
                .orElse(if (System.getProperty("os.name").startsWith("Windows")) "corepack.cmd" else "corepack"),
        )
        buildArguments.convention(emptyList())
    }

    @TaskAction
    fun buildAssets() {
        val root = assetDirectory.get()
        val output = outputSubdirectory.orNull?.let(root::dir) ?: root

        execOperations.exec {
            workingDir(packageDirectory.get().asFile)
            commandLine(corepackCommand.get(), "pnpm", "run", "build")
            args(buildArguments.get())
            args(output.asFile.absolutePath)
        }
    }
}
