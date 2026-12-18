param(
    [ValidateSet('Unit', 'Compile', 'Build', 'Device', 'Migration', 'Quality', 'Format', 'Video', 'Speech', 'Architecture', 'Downloads')]
    [string]$Stage = 'Unit',
    [string]$Device = 'emulator-5554',
    [string]$TestClass = 'io.shenread.app.MediaSourceIsolationTest'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'playback' $env:DEV_ARTIFACT_DIR
New-Item -ItemType Directory -Force -Path $artifactDirectory | Out-Null
$env:ANDROID_SERIAL = $Device
if ($Stage -in @('Speech', 'Device')) {
    & ./gradlew.bat :feature:reader:assembleDebugAndroidTest --console=plain --no-configuration-cache '-Pksp.incremental=false' *> (Join-Path $artifactDirectory 'speech-fixture-build.log')
    if ($LASTEXITCODE -ne 0) { throw 'Speech fixture build failed; see speech-fixture-build.log' }
    & (Resolve-TestingAdb) -s $Device install -r feature/reader/build/outputs/apk/androidTest/debug/reader-debug-androidTest.apk *> (Join-Path $artifactDirectory 'speech-fixture-install.log')
    if ($LASTEXITCODE -ne 0) { throw 'Speech fixture installation failed; see speech-fixture-install.log' }
}
$targets = @(switch ($Stage) {
    'Unit' {
        ':core:model:test'; '--tests'; '*MediaIdentityTest'
        ':core:data:testDebugUnitTest'; '--tests'; '*AssetSourceSnapshotTest'; '--tests'; '*PlaybackCoordinatorTest'; '--tests'; '*LocalPublicationSnifferTest'
        ':feature:reader:testDebugUnitTest'; '--tests'; '*ReadAloudControllerTest'
        ':core:domain:testDebugUnitTest'; '--tests'; '*ChangeBookSourceUseCaseTest'; '--tests'; '*FindAlternativeSourcesUseCaseTest'
    }
    'Compile' { ':feature:reader:compileDebugKotlin'; ':app:compileDebugAndroidTestKotlin' }
    'Build' { ':app:assembleDebug'; ':app:assembleDebugAndroidTest' }
    'Device' {
        ':app:connectedDebugAndroidTest'
        "-Pandroid.testInstrumentationRunnerArguments.class=$TestClass"
    }
    'Video' {
        ':feature:reader:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.feature.reader.VideoPlaybackControlsTest'
    }
    'Speech' {
        ':app:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ReadAloudWorkflowTest#textSelectionOffsetPlayerVoicesPauseAndBackStop,io.shenread.app.ReadAloudWorkflowTest#epubSelectionAnchorPlayerVoicesPauseAndBackStop'
    }
    'Downloads' {
        ':app:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.AssetDownloadsTest'
    }
    'Architecture' { ':app:testDebugUnitTest'; '--tests'; 'io.shenread.architecture.*' }
    'Migration' {
        ':core:database:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.core.database.MigrationTest#migrate24To25PreservesDownloadsAndLeavesUnknownSourcesUnassigned'
    }
    'Quality' {
        ':core:model:spotlessCheck'; ':core:model:detekt'
        ':core:data:spotlessCheck'; ':core:data:detekt'
        ':feature:reader:spotlessCheck'; ':feature:reader:detekt'
        ':feature:bookshelf:spotlessCheck'; ':feature:bookshelf:detekt'
        ':core:datastore:spotlessCheck'; ':core:datastore:detekt'
        ':core:database:spotlessCheck'; ':core:database:detekt'
        ':core:domain:spotlessCheck'; ':core:domain:detekt'
        ':core:contracts:spotlessCheck'; ':core:contracts:detekt'
        ':app:spotlessCheck'; ':app:detekt'
    }
    'Format' {
        ':core:model:spotlessApply'; ':core:data:spotlessApply'; ':core:domain:spotlessApply'
        ':core:datastore:spotlessApply'; ':core:database:spotlessApply'; ':feature:reader:spotlessApply'
        ':feature:bookshelf:spotlessApply'; ':app:spotlessApply'
    }
})
if ($Stage -in @('Format', 'Quality')) {
    $modified = @(& git diff --name-only -- '*.kt' '*.kts')
    $created = @(& git ls-files --others --exclude-standard -- '*.kt' '*.kts') |
        Where-Object { $_ -match '/(MediaIdentity|MediaIdentityTest|MediaPositionStore|Playback.*|VideoWindowActions|AssetSourceSnapshot.*|LocalMediaMetadata|MediaSourceIsolationTest|ContentMediaRequests)\.kt$' }
    $files = @($modified + $created | Sort-Object -Unique | ForEach-Object { [IO.Path]::GetFullPath((Join-Path (Get-Location).Path $_)) })
    $env:PLAYBACK_FORMAT_FILES = Join-Path $artifactDirectory 'format-files.json'
    ConvertTo-Json -InputObject $files | Set-Content -LiteralPath $env:PLAYBACK_FORMAT_FILES -Encoding utf8
    $init = Join-Path $artifactDirectory 'format.init.gradle'
    @'
gradle.projectsEvaluated {
    def changed = new groovy.json.JsonSlurper().parse(new File(System.getenv('PLAYBACK_FORMAT_FILES')))
    allprojects { p ->
        def spotless = p.extensions.findByName('spotless')
        if (spotless != null && p != p.rootProject) {
            def prefix = p.projectDir.canonicalPath.toLowerCase() + File.separator
            def own = changed.findAll { path -> new File(path).canonicalPath.toLowerCase().startsWith(prefix) }
            println "Playback format ${p.path}: ${own.size()} files"
            spotless.kotlin { target(own.findAll { path -> path.endsWith('.kt') }.collect { path -> new File(path) }) }
            spotless.kotlinGradle { target(own.findAll { path -> path.endsWith('.kts') }.collect { path -> new File(path) }) }
            p.tasks.matching { task -> task.name == 'detekt' }.configureEach {
                setSource(own.findAll { path -> path.endsWith('.kt') }.collect { path -> new File(path) })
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
$reportModules = @(switch ($Stage) {
    'Unit' { 'core/model'; 'core/data'; 'core/domain'; 'feature/reader' }
    'Architecture' { 'app' }
    'Migration' { 'core/database' }
    'Video' { 'feature/reader' }
    'Device' { 'app' }
    'Speech' { 'app' }
    'Downloads' { 'app' }
})
foreach ($module in $reportModules) {
    $relative = if ($Stage -in @('Device', 'Migration', 'Video', 'Speech', 'Downloads')) { 'build/outputs/androidTest-results/connected/debug' }
        elseif ($module -eq 'core/model') { 'build/test-results/test' } else { 'build/test-results/testDebugUnitTest' }
    $reports = Join-Path $module $relative
    if (Test-Path -LiteralPath $reports) {
        $target = Join-Path $artifactDirectory ('reports/' + $module.Replace('/', '-'))
        New-Item -ItemType Directory -Path $target -Force | Out-Null
        Copy-Item -LiteralPath $reports -Destination $target -Recurse -Force
    }
}
if ($Stage -eq 'Device') {
    $captures = Join-Path $artifactDirectory 'captures'
    New-Item -ItemType Directory -Path $captures -Force | Out-Null
    & (Resolve-TestingAdb) -s $Device pull /data/local/tmp/shenread-playback-captures/. $captures *> (Join-Path $artifactDirectory 'captures.log')
}
$receipt = [ordered]@{
    source = (Get-Location).Path
    revision = (& git rev-parse HEAD).Trim()
    command = './gradlew.bat ' + ($targets -join ' ')
    exitStatus = $status
    retention = 'Preserve playback implementation validation, including failures'
}
$receipt | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $artifactDirectory 'check.json') -Encoding utf8
if ($status -ne 0) {
    Get-Content -LiteralPath $log -Tail 100
} else {
    Get-Content -LiteralPath $log | Where-Object { $_ -match 'BUILD SUCCESSFUL|tests completed' }
}
Write-Output "Log: $log"
exit $status
