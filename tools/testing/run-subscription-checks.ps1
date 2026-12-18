param(
    [ValidateSet('Native', 'Repair', 'Symbols', 'Compile', 'Unit', 'Format', 'Quality', 'ReaderDetekt', 'Build', 'Device', 'Wide', 'Migration', 'Persistence', 'Workspace', 'CloudMock', 'Speech', 'Video', 'Migration24', 'Media', 'WorkspaceUI', 'Verify')]
    [string]$Stage = 'Unit',
    [string]$Device = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'subscription' $env:DEV_ARTIFACT_DIR
New-Item -ItemType Directory -Force -Path $artifactDirectory | Out-Null
$temporaryDirectory = if ($env:DEV_TMP_DIR) { $env:DEV_TMP_DIR } else { Join-Path $artifactDirectory 'tmp' }
New-Item -ItemType Directory -Force -Path $temporaryDirectory | Out-Null
$env:ANDROID_SERIAL = $Device
$modules = @('core:common', 'feature:reader', 'core:model', 'core:contracts', 'core:database', 'core:datastore', 'core:data', 'feature:source', 'sync:work', 'app')
[string[]]$targets = @(switch ($Stage) {
    'Native' { @(':app:assembleDebug') }
    'Repair' { @(':app:hiltJavaCompileDebug', '--rerun-tasks', '--no-daemon') }
    'Symbols' { @(':core:data:kspDebugKotlin', '--rerun', ':core:lan:kspDebugKotlin', '--rerun', '--no-build-cache') }
    'Compile' { @(':feature:source:compileDebugKotlin', ':sync:work:compileDebugKotlin', ':app:compileDebugKotlin') }
    'Unit' { @(':core:data:testDebugUnitTest', '--tests', '*ContentSource*', '--tests', '*BookImage*', '--tests', '*ContentResourceGraph*') }
    'Format' { @($modules | ForEach-Object { ":${_}:spotlessApply" }) }
    'Quality' { @($modules | ForEach-Object { ":${_}:spotlessCheck"; ":${_}:detekt" }) }
    'ReaderDetekt' { @(':feature:reader:detekt') }
    'Verify' {
        @($modules | ForEach-Object { ":${_}:spotlessCheck"; ":${_}:detekt" }) +
        @(':core:data:testDebugUnitTest', '--tests', '*ContentSource*', '--tests', '*ContentResourceGraph*', '--tests', '*BookImage*',
          ':core:source-engine:testDebugUnitTest', '--tests', '*SourceRuleSnapshotTest', '--tests', '*DiscoverySnapshotTest', '--tests', '*InlineJsRuleTest', '--tests', '*UrlRuleTest',
          ':feature:reader:testDebugUnitTest', '--tests', '*ReadAloudControllerTest', '--tests', '*DanmakuParserTest',
          ':app:testDebugUnitTest', '--tests', 'io.shenread.architecture.*', ':app:assembleDebug')
    }
    'Build' { @(':app:assembleDebug', ':app:assembleDebugAndroidTest', ':app:testDebugUnitTest', '--tests', 'io.shenread.architecture.*') }
    'Device' { @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ContentSubscriptionWorkflowTest') }
    'Wide' { @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ContentSubscriptionWorkflowTest#manageGroupsAndDebugUnsavedRulesWithoutCreatingArticles', '-Pandroid.testInstrumentationRunnerArguments.wide=true') }
    'Migration' { @(':core:database:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.database.MigrationTest#migrate22To23RetainsSubscriptionsAndCachedArticles') }
    'WorkspaceUI' { @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ContentSubscriptionWorkspaceWorkflowTest') }
    'Media' { @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ContentSubscriptionMediaTest') }
    'Workspace' { @(':core:data:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.data.repository.ContentWorkspaceTest') }
    'CloudMock' { @(':core:data:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.data.repository.ContentCloudSyncTest,io.shenread.core.data.sync.CloudProviderApiTest') }
    'Speech' { @(':app:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ChineseSpeechQualityTest,io.shenread.app.ContentSubscriptionMediaTest#articleSpeechUsesTheExistingSystemDriverAndPersistsArticlePosition', '-Pandroid.testInstrumentationRunnerArguments.ttsEngine=com.k2fsa.sherpa.onnx.tts.engine') }
    'Video' { @(':feature:reader:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.feature.reader.VideoPlaybackControlsTest') }
    'Migration24' { @(':core:database:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.database.MigrationTest#migrate23To24RetainsArticleStateAndCreatesDurableWorkspace') }
    'Persistence' { @(':core:data:connectedDebugAndroidTest', '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.data.repository.ContentSubscriptionsPersistenceTest,io.shenread.core.data.source.ContentArticleOfflineViewTest') }
})
if ($Stage -eq 'Symbols') {
    $workspaceRoot = [IO.Path]::GetFullPath((Get-Location).Path).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    $artifactRoot = [IO.Path]::GetFullPath($artifactDirectory).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    foreach ($modulePath in @('core/data', 'core/lan')) {
        $cache = [IO.Path]::GetFullPath((Join-Path $workspaceRoot "$modulePath/build/kspCaches/debug"))
        $destination = [IO.Path]::GetFullPath((Join-Path $artifactRoot ('diagnostics/' + $modulePath.Replace('/', '-'))))
        if (-not $cache.StartsWith($workspaceRoot, [StringComparison]::OrdinalIgnoreCase) -or
            -not $destination.StartsWith($artifactRoot, [StringComparison]::OrdinalIgnoreCase)) { throw 'Symbol cache target is outside the workspace or task artifacts.' }
        if (Test-Path -LiteralPath $cache) {
            if ((Get-Item -LiteralPath $cache).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Refusing to move linked cache: $cache" }
            New-Item -ItemType Directory -Path (Split-Path $destination -Parent) -Force | Out-Null
            Move-Item -LiteralPath $cache -Destination $destination
        }
    }
}
if ($Stage -eq 'Repair') {
    $workspaceRoot = [IO.Path]::GetFullPath((Get-Location).Path).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    $artifactRoot = [IO.Path]::GetFullPath($artifactDirectory).TrimEnd('\', '/') + [IO.Path]::DirectorySeparatorChar
    $modulesWithSources = & rg --files app core feature sync -g build.gradle.kts -g '!**/build/**'
    foreach ($buildFile in $modulesWithSources) {
        $modulePath = Split-Path $buildFile -Parent
        $cache = [IO.Path]::GetFullPath((Join-Path $workspaceRoot "$modulePath/build/kspCaches/debug"))
        $destination = [IO.Path]::GetFullPath((Join-Path $artifactRoot ('diagnostics/' + $modulePath.Replace('\', '-').Replace('/', '-'))))
        if (-not $cache.StartsWith($workspaceRoot, [StringComparison]::OrdinalIgnoreCase) -or -not $destination.StartsWith($artifactRoot, [StringComparison]::OrdinalIgnoreCase)) { throw 'KSP repair target is outside its workspace or artifact directory.' }
        if (Test-Path -LiteralPath $cache) {
            if ((Get-Item -LiteralPath $cache).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Refusing to move a linked cache: $cache" }
            New-Item -ItemType Directory -Path (Split-Path $destination -Parent) -Force | Out-Null
            Move-Item -LiteralPath $cache -Destination $destination
        }
    }
}
if ($Stage -in @('Format', 'Quality', 'Verify')) {
    $init = Join-Path $temporaryDirectory 'subscription-checks.gradle'
    @'
gradle.projectsEvaluated {
    allprojects { p ->
        def patterns = ['**/danmaku/Danmaku.kt', '**/ChineseSpeechQualityTest.kt', '**/Video*.kt', '**/ContentCloud*.kt', '**/subscription/*.kt', '**/ContentSource*.kt', '**/ContentReading*.kt', '**/ContentResourceGraph.kt', '**/ContentCatchupPager.kt', '**/AdaptiveMediaDownloader.kt', '**/ContentFeedParser.kt', '**/ContentArticle*.kt',
            '**/ContentOffline*.kt', '**/ContentStateJournal.kt', '**/ContentWorkspace*.kt', '**/SubscriptionReaderTools.kt', '**/ArticleSpeechContentLoader.kt', '**/ReadAloudController.kt', '**/ReadAloudService.kt', '**/BookMediaService.kt', '**/BodyReaderContent.kt', '**/MediaControls.kt', '**/ContentSubscription*.kt', '**/AssetDownloadsTest.kt', '**/Subscription*.kt',
            '**/RoomContentSubscriptions.kt', '**/SourceBookImageRepository.kt', '**/ShenReadDatabase.kt', '**/DatabaseMigrations.kt',
            '**/MigrationTest.kt', '**/LoginViewModel.kt', '**/ShenReadNavHost.kt']
        def selected = p.fileTree('src') { include patterns }
        p.tasks.matching { it.name == 'spotlessKotlin' }.configureEach { setTarget(selected) }
        p.tasks.matching { it.name == 'spotlessKotlinGradle' }.configureEach { setTarget([]) }
        p.tasks.matching { it.name == 'detekt' }.configureEach { setSource(selected) }
    }
}
'@ | Set-Content -LiteralPath $init -Encoding utf8
    $targets += @('--init-script', $init, '--no-configuration-cache')
}
if ($Stage -ne 'Native') { $targets += @('-Pksp.incremental=false', '--no-configuration-cache') }
$log = Join-Path $artifactDirectory "$Stage.log"
$restoreSize = $null
$restoreDensity = $null
if ($Stage -eq 'Wide') {
    $currentSize = (& (Resolve-TestingAdb) -s $Device shell cmd window size) -join "`n"
    $restoreSize = if ($currentSize -match 'Override size: (\d+x\d+)') { $Matches[1] } else { 'reset' }
    $currentDensity = (& (Resolve-TestingAdb) -s $Device shell cmd window density) -join "`n"
    $restoreDensity = if ($currentDensity -match 'Override density: (\d+)') { $Matches[1] } else { 'reset' }
}
$status = 1
try {
    if ($Stage -eq 'Speech') {
        & (Resolve-TestingAdb) -s $Device shell am force-stop com.k2fsa.sherpa.onnx.tts.engine
    }
    if ($Stage -eq 'Wide') {
        & (Resolve-TestingAdb) -s $Device shell cmd window size 2400x2800 | Out-Null
        & (Resolve-TestingAdb) -s $Device shell cmd window density 360 | Out-Null
    }
    & ./gradlew.bat @targets --console=plain --continue *> $log
    $status = $LASTEXITCODE
} finally {
    if ($restoreSize) { & (Resolve-TestingAdb) -s $Device shell cmd window size $restoreSize | Out-Null }
    if ($restoreDensity) { & (Resolve-TestingAdb) -s $Device shell cmd window density $restoreDensity | Out-Null }
}
foreach ($module in @('app', 'core/data', 'core/database', 'core/source-engine', 'feature/reader')) {
    $reports = if ($Stage -in @('Device', 'Wide', 'Migration', 'Persistence', 'Workspace', 'CloudMock', 'Speech', 'Video', 'Migration24', 'Media', 'WorkspaceUI')) { "$module/build/outputs/androidTest-results/connected/debug" } else { "$module/build/test-results/testDebugUnitTest" }
    if (Test-Path -LiteralPath $reports) {
        $target = Join-Path $artifactDirectory ('reports/' + $module.Replace('/', '-'))
        New-Item -ItemType Directory -Path $target -Force | Out-Null
        Copy-Item -LiteralPath $reports -Destination $target -Recurse -Force
    }
}
if ($Stage -in @('Device', 'Wide', 'Media')) {
    foreach ($name in @('content-subscription-workflow.png', 'content-subscription-manager-dark.png', 'content-subscription-debug.png', 'content-subscription-wide.png', 'subscription-eruda.png', 'subscription-native-image.png', 'subscription-native-player.png')) {
        & (Resolve-TestingAdb) -s $Device pull "/data/local/tmp/shenread-subscription-captures/$name" (Join-Path $artifactDirectory $name) 2>&1 | Out-Null
    }
}
if ($Stage -eq 'Speech') {
    & (Resolve-TestingAdb) -s $Device pull /data/local/tmp/shenread-chinese-speech-quality $artifactDirectory 2>&1 | Out-Null
}
if ($Stage -eq 'Video') {
    & (Resolve-TestingAdb) -s $Device pull /data/local/tmp/shenread-video-controls.png (Join-Path $artifactDirectory 'video-controls.png') 2>&1 | Out-Null
}
Select-String -LiteralPath $log -Pattern '^e: ', 'BUILD SUCCESSFUL', 'BUILD FAILED', '^\w.*tests completed', '^.*(Test|tests).*FAILED', 'Execution failed', '^.*\.kt:[0-9]+:[0-9]+:' | Select-Object -Last 40 | ForEach-Object { $_.Line }
[ordered]@{
    source = (Get-Location).Path; commit = (& git rev-parse HEAD); includesUncommittedChanges = $true
    command = @('./gradlew.bat') + $targets; exitCode = $status
    device = $Device; restoredSize = $restoreSize; restoredDensity = $restoreDensity
    retention = 'Keep verification report and failures for diagnosis.'
} | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $artifactDirectory 'verification.json') -Encoding utf8
Write-Output "Log: $log"
exit $status
