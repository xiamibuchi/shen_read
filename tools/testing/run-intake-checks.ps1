param(
    [ValidateSet('Unit', 'Compile', 'Build', 'Format', 'Quality', 'Architecture', 'Device', 'Ui', 'Library')]
    [string]$Stage = 'Unit'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'intake' $env:DEV_ARTIFACT_DIR
New-Item -ItemType Directory -Force -Path $artifactDirectory | Out-Null
$targets = @(switch ($Stage) {
    'Unit' {
        ':core:model:test'; '--tests'; '*WorkIdentityTest'
        ':core:data:testDebugUnitTest'; '--tests'; '*ShelfRestorePlannerTest'; '--tests'; '*DeviceLanTransferRepositoryTest'; '--tests'; '*LibraryIntakePolicyTest'
        ':core:domain:testDebugUnitTest'; '--tests'; '*BookIntakeCoordinatorTest'; '--tests'; '*AddBookToShelfUseCaseTest'
        '--tests'; '*AddSearchHitToShelfUseCaseTest'; '--tests'; '*ImportLocalBookUseCaseTest'; '--tests'; '*ChangeBookSourceUseCaseTest'
    }
    'Compile' { ':app:compileDebugKotlin'; ':app:compileDebugAndroidTestKotlin' }
    'Build' { ':app:assembleDebug'; ':app:assembleDebugAndroidTest' }
    'Architecture' { ':app:testDebugUnitTest'; '--tests'; 'io.shenread.architecture.*' }
    'Device' { ':core:data:connectedDebugAndroidTest'; '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.data.repository.ShelfRestorePlanTest,io.shenread.core.data.repository.ReadingBackupCancellationTest,io.shenread.core.data.repository.BookshelfManagementTest' }
    'Ui' { ':app:connectedDebugAndroidTest'; '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.BookIntakeWorkflowTest' }
    'Library' { ':app:connectedDebugAndroidTest'; '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.RemoteLibraryWorkflowTest#authenticatedReadonlyLibraryDeduplicatesAndUpdatesWithoutLosingBookIdentity' }
    'Format' { ':core:model:spotlessApply'; ':core:contracts:spotlessApply'; ':core:data:spotlessApply'; ':core:domain:spotlessApply'; ':core:ui:spotlessApply'; ':feature:bookshelf:spotlessApply'; ':feature:bookinfo:spotlessApply'; ':feature:reader:spotlessApply'; ':app:spotlessApply' }
    'Quality' { ':core:model:spotlessCheck'; ':core:contracts:spotlessCheck'; ':core:data:spotlessCheck'; ':core:domain:spotlessCheck'; ':core:ui:spotlessCheck'; ':feature:bookshelf:spotlessCheck'; ':feature:bookinfo:spotlessCheck'; ':feature:reader:spotlessCheck'; ':app:spotlessCheck'; ':core:model:detekt'; ':core:contracts:detekt'; ':core:data:detekt'; ':core:domain:detekt'; ':core:ui:detekt'; ':feature:bookshelf:detekt'; ':feature:bookinfo:detekt'; ':feature:reader:detekt'; ':app:detekt' }
})
if ($Stage -eq 'Format') { $targets += ':feature:settings:spotlessApply' }
if ($Stage -eq 'Format') { $targets += ':core:database:spotlessApply'; $targets += ':sync:work:spotlessApply' }
if ($Stage -eq 'Quality') { $targets += @(':feature:settings:spotlessCheck', ':feature:settings:detekt') }
if ($Stage -eq 'Quality') { $targets += @(':core:database:spotlessCheck', ':core:database:detekt', ':sync:work:spotlessCheck', ':sync:work:detekt') }
if ($Stage -in @('Format', 'Quality')) {
    $files = @(@(& git diff --name-only -- '*.kt' '*.kts') + @(& git ls-files --others --exclude-standard -- '*.kt' '*.kts') |
        Sort-Object -Unique | ForEach-Object { [IO.Path]::GetFullPath((Join-Path (Get-Location).Path $_)) })
    $env:INTAKE_CHECK_FILES = Join-Path $artifactDirectory 'files.json'
    ConvertTo-Json -InputObject $files | Set-Content -LiteralPath $env:INTAKE_CHECK_FILES -Encoding utf8
    $init = Join-Path $artifactDirectory 'checks.init.gradle'
    @'
gradle.projectsEvaluated {
    def changed = new groovy.json.JsonSlurper().parse(new File(System.getenv('INTAKE_CHECK_FILES')))
    allprojects { p ->
        def spotless = p.extensions.findByName('spotless')
        if (spotless != null && p != p.rootProject) {
            def prefix = p.projectDir.canonicalPath.toLowerCase() + File.separator
            def own = changed.findAll { path -> new File(path).canonicalPath.toLowerCase().startsWith(prefix) }
            spotless.kotlin { target(own.findAll { it.endsWith('.kt') }.collect { new File(it) }) }
            spotless.kotlinGradle { target(own.findAll { it.endsWith('.kts') }.collect { new File(it) }) }
            p.tasks.matching { it.name == 'detekt' }.configureEach {
                setSource(own.findAll { it.endsWith('.kt') }.collect { new File(it) })
            }
        }
    }
}
'@ | Set-Content -LiteralPath $init -Encoding utf8
    $targets += @('--init-script', $init, '--no-build-cache')
    if ($Stage -eq 'Quality') { $targets += '--continue' }
}
$log = Join-Path $artifactDirectory "$Stage.log"
& ./gradlew.bat @targets --console=plain --no-configuration-cache '-Pksp.incremental=false' *> $log
$status = $LASTEXITCODE
$reports = @(switch ($Stage) {
    'Unit' { 'core/model/build/test-results/test'; 'core/domain/build/test-results/testDebugUnitTest'; 'core/data/build/test-results/testDebugUnitTest' }
    'Device' { 'core/data/build/outputs/androidTest-results/connected/debug' }
    'Ui' { 'app/build/outputs/androidTest-results/connected/debug' }
    'Library' { 'app/build/outputs/androidTest-results/connected/debug' }
    'Architecture' { 'app/build/test-results/testDebugUnitTest' }
})
foreach ($report in $reports) {
    if (Test-Path -LiteralPath $report) {
        $target = Join-Path $artifactDirectory $report
        New-Item -ItemType Directory -Path (Split-Path $target -Parent) -Force | Out-Null
        Copy-Item -LiteralPath $report -Destination $target -Recurse -Force
    }
}
@{ source = (& git rev-parse HEAD); stage = $Stage; command = "gradlew.bat $($targets -join ' ')"; exitStatus = $status; retention = 'Keep failures and final verification evidence' } |
    ConvertTo-Json | Set-Content (Join-Path $artifactDirectory 'receipt.json') -Encoding utf8
Get-Content -LiteralPath $log -Tail 35
Write-Output "Artifacts: $artifactDirectory"
exit $status
