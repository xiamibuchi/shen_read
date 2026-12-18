param(
    [string]$Device = 'emulator-5554',
    [string]$Sample = 'build/acceptance/epub-layout/samples/kusamakura.epub',
    [string]$PublisherSample = 'build/acceptance/epub-layout/samples/dpfj-viewsamples.epub',
    [string]$OutputDirectory = 'build/acceptance/epub-layout/runs',
    [string]$Kinds = 'kusamakura,dpfj,normal,horizontal,japanese,classical,fullpage,mixed',
    [switch]$NoBuild,
    [switch]$Experience
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'comic-environment.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$configuration = Get-ComicEnvironment
$saved = Set-ComicEnvironment $configuration
$run = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 6)
$directory = [IO.Path]::GetFullPath((Join-Path $OutputDirectory $run))
New-Item -ItemType Directory -Path $directory -Force | Out-Null
$adb = Join-Path $configuration.Sdk 'platform-tools/adb.exe'
$receipt = [ordered]@{ run = $run; device = $Device; status = 'running'; scope = 'EPUB real application layout audit'; experience = [bool]$Experience }
$remote = "/data/local/tmp/shenread-layout-$run.epub"

function Invoke-AuditTool([string]$Executable, [string[]]$ToolArguments, [string]$LogName) {
    $old = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & $Executable @ToolArguments > (Join-Path $directory $LogName) 2>&1
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $old }
    if ($code -ne 0) { throw "$LogName failed ($code)" }
}

Push-Location $workspace
try {
    if ($Device -ne 'emulator-5554') { throw 'This audit is fixed to emulator-5554' }
    $receipt.sourceHead = (& git rev-parse HEAD).Trim()
    $receipt.sourceDirty = [bool](& git status --porcelain)
    $receipt.avd = (& $adb -s $Device emu avd name | Select-Object -First 1).Trim()
    if ($receipt.avd -ne 'ShenRead_Phone_API36') { throw 'Unexpected emulator AVD' }
    $receipt.api = (& $adb -s $Device shell getprop ro.build.version.sdk).Trim()
    if ($receipt.api -ne '36') { throw 'Unexpected Android API level' }
    & $adb -s $Device shell dumpsys webviewupdate > (Join-Path $directory 'webview.txt')
    if (-not $NoBuild) {
        Invoke-AuditTool (Join-Path $workspace 'gradlew.bat') @(':app:assembleDebug', ':app:assembleDebugAndroidTest', '--console=plain') 'build.log'
    }
    $receipt.builtThisInvocation = -not $NoBuild
    $appDir = Join-Path $workspace 'app/build/outputs/apk/debug'
    $testDir = Join-Path $workspace 'app/build/outputs/apk/androidTest/debug'
    $appMetadata = Get-Content (Join-Path $appDir 'output-metadata.json') -Raw | ConvertFrom-Json
    $testMetadata = Get-Content (Join-Path $testDir 'output-metadata.json') -Raw | ConvertFrom-Json
    if ($appMetadata.applicationId -ne 'io.shenread.app.debug') { throw 'Only Debug applications are allowed' }
    $apk = Join-Path $appDir $appMetadata.elements[0].outputFile
    $testApk = Join-Path $testDir $testMetadata.elements[0].outputFile
    $receipt.applicationId = $appMetadata.applicationId
    $receipt.apkSha256 = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    $receipt.testApkSha256 = (Get-FileHash -LiteralPath $testApk -Algorithm SHA256).Hash
    $receipt.sampleSha256 = (Get-FileHash -LiteralPath $Sample -Algorithm SHA256).Hash
    $receipt.sampleSource = 'https://raw.githubusercontent.com/pmstss/epub-books/master/kusamakura-japanese-vertical-writing.epub'
    Invoke-AuditTool $adb @('-s', $Device, 'install', '-r', '-t', '-g', $apk) 'install-app.log'
    Invoke-AuditTool $adb @('-s', $Device, 'install', '-r', '-t', '-g', $testApk) 'install-test.log'
    $installed = ((& $adb -s $Device shell pm path $appMetadata.applicationId | Select-Object -First 1) -replace '^package:', '').Trim()
    $receipt.installedApkSha256 = ((& $adb -s $Device shell sha256sum $installed) -split '\s+')[0].ToUpperInvariant()
    if ($receipt.apkSha256 -ne $receipt.installedApkSha256) { throw 'Installed APK hash does not match build output' }
    $installedTest = ((& $adb -s $Device shell pm path $testMetadata.applicationId | Select-Object -First 1) -replace '^package:', '').Trim()
    $receipt.installedTestApkSha256 = ((& $adb -s $Device shell sha256sum $installedTest) -split '\s+')[0].ToUpperInvariant()
    if ($receipt.testApkSha256 -ne $receipt.installedTestApkSha256) { throw 'Installed test APK hash does not match build output' }
    Invoke-AuditTool $adb @('-s', $Device, 'push', (Resolve-Path $Sample).Path, $remote) 'push.log'
    $publisherRemote = "/data/local/tmp/shenread-layout-publisher-$run.epub"
    Invoke-AuditTool $adb @('-s', $Device, 'push', (Resolve-Path $PublisherSample).Path, $publisherRemote) 'push-publisher.log'
    $receipt.publisherSampleSha256 = (Get-FileHash -LiteralPath $PublisherSample -Algorithm SHA256).Hash
    $receipt.publisherSampleSource = 'https://dpfj.or.jp/sites/wp-content/uploads/2012/12/ebpaj-viewsamples-201511011.zip'
    Invoke-AuditTool $adb @('-s', $Device, 'shell', 'am', 'instrument', '-w', '-r',
        '-e', 'class', 'io.shenread.app.EpubLayoutAuditTest', '-e', 'epubLayoutAudit', 'true',
        '-e', 'samplePath', $remote, '-e', 'auditRun', $run,
        '-e', 'publisherSamplePath', $publisherRemote,
        '-e', 'auditKinds', $Kinds,
        '-e', 'readingExperience', $Experience.ToString().ToLowerInvariant(),
        'io.shenread.app.debug.test/io.shenread.app.HiltTestRunner') 'instrumentation.log'
    Invoke-AuditTool $adb @('-s', $Device, 'pull', "/sdcard/Android/data/io.shenread.app.debug/files/epub-layout-audit/$run/.", $directory) 'pull.log'
    $measurements = Get-Content (Join-Path $directory 'measurements.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $receipt.counts = [ordered]@{ passed = $measurements.passed; failed = $measurements.failed; skipped = $measurements.skipped; harnessErrors = @($measurements.harnessErrors).Count }
    $log = Get-Content (Join-Path $directory 'instrumentation.log') -Raw
    if ($log -notmatch 'OK \(1 test\)' -or $receipt.counts.harnessErrors) { throw 'Instrumentation did not complete cleanly; inspect harnessErrors and instrumentation.log' }
    $receipt.status = if ($measurements.failed) { 'completed-with-findings' } else { 'passed' }
} catch {
    $receipt.status = 'blocked'
    $receipt.failure = $_.Exception.Message
} finally {
    $receipt.completedAt = Get-Date -Format o
    $receipt | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $directory 'receipt.json') -Encoding UTF8
    Restore-ComicEnvironment $saved
    Pop-Location
}
Write-Output "Status: $($receipt.status); counts: $($receipt.counts | ConvertTo-Json -Compress)"
if ($receipt.failure) { Write-Output "Failure summary: $($receipt.failure)" }
Write-Output "Artifacts: $directory"
if ($receipt.status -eq 'blocked') { exit 1 }
