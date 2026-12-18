param(
    [ValidateSet('Unit', 'Build', 'Device', 'E2E', 'All')][string]$Stage = 'All',
    [string]$Device = 'emulator-5554',
    [string]$SdkRoot = '',
    [string]$JavaHome = '',
    [string]$NodeHome = '',
    [string]$Maestro = '',
    [string]$OutputDirectory = '',
    [switch]$NoBuild,
    [switch]$CaptureEvidence
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
. (Join-Path $PSScriptRoot 'comic-environment.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$configuration = Get-ComicEnvironment $SdkRoot $JavaHome $NodeHome
$savedEnvironment = Set-ComicEnvironment $configuration
$runId = (Get-Date -Format 'yyyyMMddHHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8)
$runDirectory = Join-Path (Get-TestingArtifactDirectory $workspace 'comic' $OutputDirectory) $runId
New-Item -ItemType Directory -Path $runDirectory -Force | Out-Null
$counts = @{ passed = 0; failed = 0; skipped = 0 }
$results = [Collections.Generic.List[object]]::new()
$failure = $null
$remoteFixture = $null
$remoteDownload = $null
$handwritingOriginal = $null
$adb = Join-Path $configuration.Sdk 'platform-tools/adb.exe'
$gradle = Join-Path $workspace 'gradlew.bat'
$receipt = [ordered]@{ run = $runId; stage = $Stage; device = $Device; status = 'running'; stages = $results }

function Invoke-ComicTool([string]$Executable, [string[]]$ToolArguments, [string]$LogName, [switch]$AllowFailure) {
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & $Executable @ToolArguments > (Join-Path $runDirectory $LogName) 2>&1
        $status = $LASTEXITCODE
    } finally { $ErrorActionPreference = $previousPreference }
    if ($status -ne 0 -and -not $AllowFailure) { throw "$LogName failed (exit $status); see the saved log" }
    return $status
}

function Invoke-ComicGradle([string[]]$Targets, [string]$LogName) {
    $arguments = $Targets + @('--console=plain', "-Dorg.gradle.java.installations.paths=$($configuration.Java)")
    [void](Invoke-ComicTool $gradle $arguments $LogName)
}

function Add-ComicJUnit([string]$Path, [string]$Label, [string]$ClassPattern = '*') {
    $files = @(Get-ChildItem -LiteralPath $Path -Filter '*.xml' -Recurse | Where-Object { $_.Name -like "TEST-$ClassPattern.xml" })
    if (-not $files.Count) { throw "$Label did not generate JUnit XML" }
    $destination = Join-Path $runDirectory "reports/$Label"
    New-Item -ItemType Directory -Path $destination -Force | Out-Null
    foreach ($file in $files) {
        Copy-Item -LiteralPath $file.FullName -Destination $destination
        [xml]$xml = Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8
        foreach ($case in @($xml.SelectNodes('//testcase'))) {
            $problem = $case.SelectSingleNode('failure|error|skipped')
            if ($problem -and $problem.Name -eq 'skipped') { $counts.skipped++ }
            elseif ($problem) { $counts.failed++ }
            else { $counts.passed++ }
        }
    }
}

function Get-ComicApk([string]$Directory) {
    $metadataPath = Join-Path $workspace "$Directory/output-metadata.json"
    $metadata = Get-Content -LiteralPath $metadataPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if (@($metadata.elements).Count -ne 1) { throw "Expected a single APK in $Directory" }
    [PSCustomObject]@{
        path = (Join-Path (Split-Path $metadataPath) $metadata.elements[0].outputFile)
        package = $metadata.applicationId
    }
}

function Install-ComicApk($Apk, [string]$Label) {
    [void](Invoke-ComicTool $adb @('-s', $Device, 'install', '-r', '-t', '-g', $Apk.path) "$Label-install.log")
}

function Invoke-ComicDeviceTests([string]$Module, [string]$Classes, [string]$Runner, [int]$Expected, [string]$Label) {
    $apk = Get-ComicApk "$Module/build/outputs/apk/androidTest/debug"
    Install-ComicApk $apk $Label
    $component = "$($apk.package)/$Runner"
    $arguments = @('-s', $Device, 'shell', 'am', 'instrument', '-w', '-r', '-e', 'class', $Classes)
    if ($Module -eq 'app') {
        $arguments += @('-e', 'comicFixture', $remoteFixture, '-e', 'comicRunId', $runId)
        if ($CaptureEvidence) { $arguments += @('-e', 'comicCaptureEvidence', 'true') }
    }
    $arguments += $component
    $exitCode = Invoke-ComicTool $adb $arguments "$Label-device.log" -AllowFailure
    $lines = Get-Content -LiteralPath (Join-Path $runDirectory "$Label-device.log") -Encoding UTF8
    $cases = [Collections.Generic.List[object]]::new()
    $testName = 'runner'
    $testClass = $Classes
    $stack = ''
    foreach ($line in $lines) {
        if ($line -match '^INSTRUMENTATION_STATUS: test=(.+)$') { $testName = $matches[1] }
        elseif ($line -match '^INSTRUMENTATION_STATUS: class=(.+)$') { $testClass = $matches[1] }
        elseif ($line -match '^INSTRUMENTATION_STATUS: stack=(.+)$') { $stack = $matches[1] }
        elseif ($line -match '^INSTRUMENTATION_STATUS_CODE:\s*(-?\d+)') {
            $status = [int]$matches[1]
            if ($status -eq 1 -or $status -eq 2) { continue }
            $state = if ($status -eq 0) { 'passed' } elseif ($status -in @(-3, -4)) { 'skipped' } else { 'failed' }
            $counts[$state]++
            $cases.Add([ordered]@{ name = $testName; class = $testClass; status = $state; message = $stack })
            $stack = ''
        }
    }
    $cases | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath (Join-Path $runDirectory "$Label-cases.json") -Encoding UTF8
    $results.Add([ordered]@{ name = $Label; tests = $cases.Count; expected = $Expected; apk = $apk.package; exit = $exitCode })
    $bad = @($cases | Where-Object { $_.status -ne 'passed' })
    if ($exitCode -ne 0 -or $cases.Count -ne $Expected -or $bad.Count) {
        $details = ($bad | ForEach-Object { "$($_.class)#$($_.name): $($_.status) $($_.message)" }) -join '; '
        throw "$Label device tests: $($cases.Count)/$Expected received. $details"
    }
}

Push-Location $workspace
try {
    if (-not (Test-Path -LiteralPath (Join-Path $configuration.Java 'bin/java.exe'))) { throw 'Run setup-comic-emulator.ps1 first' }
    $receipt['sourceHead'] = (& git rev-parse HEAD).Trim()
    if ($Stage -in @('Unit', 'All')) {
        Invoke-ComicGradle @(':core:model:test', '--tests', '*ReaderAppearanceTest', ':core:comic:test', ':core:ui:testDebugUnitTest', ':feature:reader:testDebugUnitTest', '--tests', '*Comic*Test', ':core:data:testDebugUnitTest', '--tests', '*ComicLocatorPersistenceTest') 'unit.log'
        Add-ComicJUnit 'core/model/build/test-results/test' 'appearance' '*ReaderAppearanceTest'
        Add-ComicJUnit 'core/comic/build/test-results/test' 'core-comic'
        Add-ComicJUnit 'core/ui/build/test-results/testDebugUnitTest' 'core-ui'
        Add-ComicJUnit 'feature/reader/build/test-results/testDebugUnitTest' 'reader' '*Comic*'
        Add-ComicJUnit 'core/data/build/test-results/testDebugUnitTest' 'persistence' '*ComicLocatorPersistenceTest'
        $results.Add([ordered]@{ name = 'Unit'; status = 'passed' })
        if ($counts.failed -or $counts.skipped) { throw 'Unit reports contain failed or skipped tests' }
    }
    if ($Stage -eq 'Build' -or ($Stage -in @('All', 'Device', 'E2E') -and -not $NoBuild)) {
        Invoke-ComicGradle @(':app:assembleDebug', ':app:assembleDebugAndroidTest', ':core:ui:assembleDebugAndroidTest', ':core:datastore:assembleDebugAndroidTest') 'build.log'
        $results.Add([ordered]@{ name = 'Build'; status = 'passed' })
    }
    if ($Stage -in @('All', 'Device', 'E2E')) {
        [void](Invoke-ComicTool $adb @('-s', $Device, 'get-state') 'device.log')
        $app = Get-ComicApk 'app/build/outputs/apk/debug'
        if ($app.package -ne 'io.shenread.app.debug') { throw 'Only the Debug application may be installed by this runner' }
        Install-ComicApk $app 'app'
        $receipt['applicationId'] = $app.package
        $receipt['apkSha256'] = (Get-FileHash -LiteralPath $app.path -Algorithm SHA256).Hash
        $fixtureName = "ComicAutomation-$runId"
        $fixture = Join-Path $runDirectory "$fixtureName.cbz"
        [void](Invoke-ComicTool (Join-Path $configuration.Java 'bin/java.exe') @('tools/testing/ComicFixture.java', $fixture, $runId) 'fixture.log')
        $receipt['fixtureSha256'] = (Get-FileHash -LiteralPath $fixture -Algorithm SHA256).Hash
        $remoteFixture = "/data/local/tmp/shenread-comic-$runId.cbz"
        [void](Invoke-ComicTool $adb @('-s', $Device, 'push', $fixture, $remoteFixture) 'fixture-push.log')
        if ($Stage -in @('All', 'Device')) {
            Invoke-ComicDeviceTests 'core/ui' 'io.shenread.core.ui.component.ComicPageReaderHostTest,io.shenread.core.ui.component.ComicRegionTilesTest,io.shenread.core.ui.component.ComicZoomGesturesTest,io.shenread.core.ui.component.ComicPageRulesHostTest' 'androidx.test.runner.AndroidJUnitRunner' 26 'host'
            Invoke-ComicDeviceTests 'core/datastore' 'io.shenread.core.datastore.ComicSettingsCodecTest,io.shenread.core.datastore.ComicPageRulesStoreTest' 'androidx.test.runner.AndroidJUnitRunner' 6 'settings'
            Invoke-ComicDeviceTests 'app' 'io.shenread.app.ComicReadingWorkflowTest,io.shenread.app.ComicWebtoonVisualAcceptanceTest' 'io.shenread.app.HiltTestRunner' 9 'workflow'
            if ($CaptureEvidence) {
                $captureDirectory = Join-Path $runDirectory 'captures'
                New-Item -ItemType Directory -Path $captureDirectory -Force | Out-Null
                [void](Invoke-ComicTool $adb @('-s', $Device, 'pull', "/sdcard/Android/data/$($app.package)/files/comic-acceptance/$runId/.", $captureDirectory) 'captures.log')
            }
        }
        if ($Stage -in @('All', 'E2E')) {
            [void](Invoke-ComicTool $adb @('-s', $Device, 'shell', 'settings', 'get', 'secure', 'stylus_handwriting_enabled') 'handwriting-original.log')
            $handwritingOriginal = (Get-Content -LiteralPath (Join-Path $runDirectory 'handwriting-original.log') -Raw -Encoding UTF8).Trim()
            [void](Invoke-ComicTool $adb @('-s', $Device, 'shell', 'settings', 'put', 'secure', 'stylus_handwriting_enabled', '0') 'handwriting-disable.log')
            [void](Invoke-ComicTool $adb @('-s', $Device, 'shell', 'am', 'start', '-S', '-W', '-f', '0x10008000', '-n', "$($app.package)/io.shenread.app.MainActivity") 'maestro-start.log')
            if (-not $Maestro) { $Maestro = Get-MaestroExecutable $workspace }
            if (-not (Test-Path -LiteralPath $Maestro)) {
                $Maestro = Join-Path ([IO.Path]::GetPathRoot($workspace)) 'dev-data/tools/maestro/2.12.1/maestro/bin/maestro.bat'
            }
            if (-not (Test-Path -LiteralPath $Maestro)) { throw 'Maestro is missing; use tools/testing/install-maestro.ps1' }
            $remoteDownload = "/sdcard/Download/$fixtureName.cbz"
            [void](Invoke-ComicTool $adb @('-s', $Device, 'push', $fixture, $remoteDownload) 'maestro-fixture-push.log')
            $report = Join-Path $runDirectory 'maestro-junit.xml'
            $arguments = @('test', '--device', $Device, '--no-ansi', '--format', 'JUNIT', '--output', $report, '--test-output-dir', (Join-Path $runDirectory 'maestro'), '-e', "APP_ID=$($app.package)", '-e', "BOOK_TITLE=$fixtureName", '-e', "FIXTURE_FILE=$fixtureName.cbz", '.maestro/comic-reading.yaml')
            $maestroExit = Invoke-ComicTool $Maestro $arguments 'maestro.log' -AllowFailure
            if (-not (Test-Path -LiteralPath $report)) { throw 'Maestro did not generate its JUnit report' }
            [xml]$xml = Get-Content -LiteralPath $report -Raw -Encoding UTF8
            $cases = @($xml.SelectNodes('//testcase'))
            $bad = @($cases | Where-Object { $_.SelectSingleNode('failure|error|skipped') })
            $skipped = @($cases | Where-Object { $_.SelectSingleNode('skipped') })
            $counts.passed += $cases.Count - $bad.Count
            $counts.failed += $bad.Count - $skipped.Count
            $counts.skipped += $skipped.Count
            if ($maestroExit -ne 0 -or $cases.Count -ne 1 -or $bad.Count) { throw 'Maestro comic import/restart flow failed; see maestro.log' }
            $results.Add([ordered]@{ name = 'Maestro'; tests = 1; status = 'passed' })
        }
    }
    $receipt['status'] = 'passed'
} catch {
    $failure = ($_.Exception.Message -replace '[\r\n]+', ' ').Trim()
    $receipt['status'] = 'failed'
} finally {
    if ($null -ne $handwritingOriginal) {
        $restoreArguments = @('-s', $Device, 'shell', 'settings')
        if ($handwritingOriginal -eq 'null') { $restoreArguments += @('delete', 'secure', 'stylus_handwriting_enabled') }
        else { $restoreArguments += @('put', 'secure', 'stylus_handwriting_enabled', $handwritingOriginal) }
        $restoreExit = Invoke-ComicTool $adb $restoreArguments 'handwriting-restore.log' -AllowFailure
        if ($restoreExit -ne 0) {
            $failure = 'Failed to restore the device handwriting setting; see handwriting-restore.log'
            $receipt['status'] = 'failed'
        }
    }
    if ($remoteFixture) { [void](Invoke-ComicTool $adb @('-s', $Device, 'shell', 'rm', $remoteFixture) 'fixture-cleanup.log' -AllowFailure) }
    if ($remoteDownload) { [void](Invoke-ComicTool $adb @('-s', $Device, 'shell', 'rm', $remoteDownload) 'download-cleanup.log' -AllowFailure) }
    $receipt['counts'] = $counts
    $receipt['failure'] = $failure
    $receipt['completedAt'] = (Get-Date -Format o)
    $receipt | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $runDirectory 'receipt.json') -Encoding UTF8
    Pop-Location
    Restore-ComicEnvironment $savedEnvironment
}
Write-Output "Passed: $($counts.passed); Failed: $($counts.failed); Skipped: $($counts.skipped)"
Write-Output "Failure summary: $(if ($failure) { $failure } else { 'none' })"
Write-Output "Artifacts: $runDirectory"
if ($failure) { exit 1 }
