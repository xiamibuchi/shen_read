param(
    [ValidateSet('Compile', 'Unit', 'Quality', 'Format', 'Build', 'Device', 'Migration', 'Symbols')]
    [string]$Stage = 'Unit',
    [string]$Device = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'library' $env:DEV_ARTIFACT_DIR
New-Item -ItemType Directory -Force -Path $artifactDirectory | Out-Null
$temporaryDirectory = if ($env:DEV_TMP_DIR) { $env:DEV_TMP_DIR } else { Join-Path $artifactDirectory 'tmp' }
New-Item -ItemType Directory -Force -Path $temporaryDirectory | Out-Null
$targets = switch ($Stage) {
    'Symbols' { @(':feature:reader:kspDebugKotlin', '-Pksp.incremental=false', '--rerun-tasks') }
    'Compile' { @(':feature:bookshelf:compileDebugKotlin', ':sync:work:compileDebugKotlin', ':app:compileDebugKotlin') }
    'Unit' { @(':core:data:testDebugUnitTest', '--tests', '*remotelibrary*', '--tests', '*download*', ':core:domain:testDebugUnitTest', '--tests', '*FindBookByUrlUseCaseTest*', '--tests', '*AddSearchHitToShelfUseCaseTest*', ':feature:bookshelf:testDebugUnitTest', '--tests', '*downloads*') }
    'Quality' { @(':core:datastore:spotlessCheck', ':core:contracts:spotlessCheck', ':core:model:spotlessCheck', ':core:domain:spotlessCheck', ':core:database:spotlessCheck', ':core:data:spotlessCheck', ':feature:bookshelf:spotlessCheck', ':sync:work:spotlessCheck', ':app:spotlessCheck', ':core:datastore:detekt', ':core:contracts:detekt', ':core:data:detekt', ':feature:bookshelf:detekt', ':core:database:detekt', ':core:domain:detekt', ':core:model:detekt', ':sync:work:detekt', ':app:detekt') }
    'Format' { @(':core:datastore:spotlessApply', ':core:contracts:spotlessApply', ':core:model:spotlessApply', ':core:domain:spotlessApply', ':core:database:spotlessApply', ':core:data:spotlessApply', ':feature:bookshelf:spotlessApply', ':sync:work:spotlessApply', ':app:spotlessApply') }
    'Build' { @(':app:assembleDebug', ':app:assembleDebugAndroidTest', ':core:database:assembleDebugAndroidTest', ':core:data:assembleDebugAndroidTest', ':app:testDebugUnitTest', '--tests', 'io.shenread.architecture.*') }
    'Device' { @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.RemoteLibraryWorkflowTest,io.shenread.app.DownloadsWorkflowTest,io.shenread.app.AssetDownloadsTest') }
    'Migration' { @(':core:database:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.database.MigrationTest#migrate21To22MovesLibraryTransfersToCommonQueue') }
}
if ($Stage -in @('Device', 'Migration')) { $env:ANDROID_SERIAL = $Device }
if ($Stage -in @('Format', 'Quality')) {
    $init = Join-Path $temporaryDirectory 'library-checks.gradle'
    @'
gradle.projectsEvaluated {
    allprojects { p ->
        def patterns = ['**/remotelibrary/*.kt', '**/library/*.kt', '**/RemoteLibrary*.kt', '**/RemoteBookLink*.kt',
            '**/download/*.kt', '**/LibraryBookResolver.kt', '**/BookAssetDownloads.kt', '**/DownloadTaskDao.kt', '**/DownloadTaskStore.kt', '**/RemoteLibraryDao.kt', '**/AssetDownloadNotifications.kt', '**/AssetDownloadsTest.kt', '**/DownloadsWorkflowTest.kt', '**/DownloadBookWorker.kt', '**/FollowDownloadWorkerTest.kt', '**/LibraryImportWorker.kt', '**/FindBookByUrlUseCase*.kt', '**/AddSearchHitToShelfUseCase*.kt', '**/ManagedLocalBookRepository.kt',
            '**/ManagedLocalPublicationRepository.kt', '**/LocalPublicationDao.kt', '**/ShenReadDatabase.kt',
            '**/DatabaseMigrations.kt', '**/MigrationTest.kt', '**/BookshelfScreen.kt', '**/ShelfControls.kt',
            '**/downloads/*.kt', '**/ShenReadApplication.kt', '**/SourceNavigationViewModel.kt']
        def selected = p.fileTree('src') { include patterns }
        p.tasks.matching { it.name == 'spotlessKotlin' }.configureEach { setTarget(selected) }
        p.tasks.matching { it.name == 'spotlessKotlinGradle' }.configureEach { setTarget([]) }
        p.tasks.matching { it.name == 'detekt' }.configureEach { setSource(selected) }
    }
}
'@ | Set-Content -LiteralPath $init -Encoding utf8
    $targets += @('--init-script', $init, '--no-configuration-cache')
}
$log = Join-Path $artifactDirectory "$Stage.log"
& ./gradlew.bat @targets --console=plain --continue *> $log
$status = $LASTEXITCODE
if ($Stage -eq 'Unit') {
    foreach ($module in @('core/data', 'core/domain', 'feature/bookshelf')) {
        $source = Join-Path $module 'build/test-results/testDebugUnitTest'
        $destination = Join-Path $artifactDirectory ('unit-results/' + $module.Replace('/', '-'))
        New-Item -ItemType Directory -Path $destination -Force | Out-Null
        Copy-Item -Path (Join-Path $source 'TEST-*.xml') -Destination $destination -Force
    }
}
if ($Stage -eq 'Migration') {
    Copy-Item -LiteralPath 'core/database/build/outputs/androidTest-results/connected/debug' -Destination (Join-Path $artifactDirectory 'migration-results') -Recurse -Force
}
if ($Stage -eq 'Build') {
    Copy-Item -LiteralPath 'app/build/outputs/apk/debug' -Destination (Join-Path $artifactDirectory 'apk') -Recurse -Force
    Copy-Item -LiteralPath 'app/build/test-results/testDebugUnitTest' -Destination (Join-Path $artifactDirectory 'architecture-results') -Recurse -Force
}
if ($Stage -eq 'Device') {
    $destination = Join-Path $artifactDirectory 'device-results'
    New-Item -ItemType Directory -Path $destination -Force | Out-Null
    Copy-Item -LiteralPath 'app/build/outputs/androidTest-results/connected/debug' -Destination $destination -Recurse -Force
    foreach ($name in @('common-download-library-workflow.png', 'remote-library-url-workflow.png', 'remote-library-nas-workflow.png', 'remote-library-nas-dark-workflow.png')) {
        & (Resolve-TestingAdb) -s $Device pull "/data/local/tmp/shenread-library-tests/$name" (Join-Path $destination $name) 2>&1 | Out-Null
    }
}
$receipt = [ordered]@{
    source = (Get-Location).Path
    sourceCommit = (& git rev-parse HEAD)
    includesUncommittedChanges = $true
    stage = $Stage
    command = @('./gradlew.bat') + $targets + @('--console=plain', '--continue')
    exitCode = $status
    retention = if ($status -eq 0) { 'Keep final verification reports and APK; intermediate successes may be removed explicitly.' } else { 'Keep failure for diagnosis.' }
}
$receipt | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath (Join-Path $artifactDirectory 'check.json') -Encoding utf8
Get-Content -LiteralPath $log | Select-String '^e:|^.*FAILED.*$|^BUILD |^.*> .*FAILED.*$|^.*\.kt:.*\[.*\]$|^.*tests completed.*$|^.*failures.*$'
Write-Host "Log: $log"
exit $status
