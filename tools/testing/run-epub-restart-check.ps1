param(
    [Parameter(Mandatory = $true)][string]$FixtureDirectory,
    [string]$Kinds = 'normal,horizontal,japanese',
    [string]$Maestro = '',
    [string]$OutputDirectory = 'build/acceptance/epub-experience/restart',
    [string]$ReviewRun = ''
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'comic-environment.ps1')
if (-not $ReviewRun -and -not $Maestro) {
    $workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
    $Maestro = Get-MaestroExecutable $workspace
}
$configuration = Get-ComicEnvironment
$saved = Set-ComicEnvironment $configuration
$adb = Join-Path $configuration.Sdk 'platform-tools/adb.exe'
$device = 'emulator-5554'
$run = Get-Date -Format 'yyyyMMdd-HHmmss'
$directory = [IO.Path]::GetFullPath((Join-Path $OutputDirectory $run))
if (-not $ReviewRun) { New-Item -ItemType Directory -Force -Path $directory | Out-Null }
$receipt = [ordered]@{ device = $device; status = 'running'; cases = @() }
$handwriting = $null
$remote = $null
$analytics = $env:MAESTRO_CLI_NO_ANALYTICS

function Invoke-RestartTool([string]$Executable, [string[]]$Arguments, [string]$Log) {
    $preference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        & $Executable @Arguments > (Join-Path $directory $Log) 2>&1
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $preference }
    if ($code -ne 0) { throw "$Log failed: $code" }
}

function Assert-RestartDeviceIdle {
    $active = @(& $adb -s $device shell dumpsys activity | Select-String 'mClass=.*mFinished=false')
    $other = @($active | Where-Object { $_.Line -notmatch 'maestro' })
    if ($other.Count) { throw 'Another instrumentation is using this emulator; do not run Maestro concurrently' }
}

function Get-InstalledRestartHash {
    $path = ((& $adb -s $device shell pm path io.shenread.app.debug | Select-Object -First 1) -replace '^package:', '').Trim()
    return ((& $adb -s $device shell sha256sum $path) -split '\s+')[0].ToUpperInvariant()
}

function Initialize-ReaderPixelReview {
    Add-Type -AssemblyName System.Drawing
    if ('ShenReadEpubPixelReview' -as [type]) { return }
    Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @'
using System;
using System.Drawing;
public static class ShenReadEpubPixelReview {
    public static double Compare(string left, string right, int rounding) {
        using (var a = new Bitmap(left)) using (var b = new Bitmap(right)) {
            if (a.Width != b.Width || a.Height != b.Height) return 1;
            double best = 1;
            for (int dy = -rounding; dy <= rounding; dy++)
            for (int dx = -rounding; dx <= rounding; dx++) {
                int changed = 0, total = 0;
                for (int y = (int)(a.Height * .12); y < a.Height * .9; y += 4)
                for (int x = (int)(a.Width * .04); x < a.Width * .96; x += 4) {
                    var p = a.GetPixel(x, y); var q = b.GetPixel(x + dx, y + dy);
                    if (Math.Max(Math.Abs(p.R-q.R), Math.Max(Math.Abs(p.G-q.G), Math.Abs(p.B-q.B))) > 24) changed++;
                    total++;
                }
                best = Math.Min(best, (double)changed / total);
            }
            return best;
        }
    }
}
'@
}

function Get-ReaderImage([string]$CaseDirectory, [string]$Step) {
    $images = @(Get-ChildItem -LiteralPath $CaseDirectory -Recurse -Filter "reader-$Step.png")
    if ($images.Count -ne 1) { throw "Expected one $Step screenshot, found $($images.Count)" }
    return $images[0].FullName
}

function Get-ReaderVisualReview([string]$CaseDirectory) {
    $initial = Get-ReaderImage $CaseDirectory 'initial'
    $advanced = Get-ReaderImage $CaseDirectory 'advanced'
    $savedImage = Get-ReaderImage $CaseDirectory 'saved'
    $reopened = Get-ReaderImage $CaseDirectory 'reopened'
    $forward = [ShenReadEpubPixelReview]::Compare($initial, $advanced, 0)
    $backward = [ShenReadEpubPixelReview]::Compare($advanced, $savedImage, 0)
    $resume = [ShenReadEpubPixelReview]::Compare($savedImage, $reopened, 1)
    return @{ forwardDifference = $forward; backwardDifference = $backward; resumeDifference = $resume;
        roundingTolerancePx = 1; passed = $forward -gt .0001 -and $backward -gt .0001 -and $resume -lt .02 }
}

if ($ReviewRun) {
    try {
        Initialize-ReaderPixelReview
        $reviewDirectory = [IO.Path]::GetFullPath($ReviewRun)
        $review = Get-Content -LiteralPath (Join-Path $reviewDirectory 'receipt.json') -Raw -Encoding UTF8 | ConvertFrom-Json
        $review | Add-Member -NotePropertyName originalStatus -NotePropertyValue $review.status
        $review | Add-Member -NotePropertyName reviewMethod -NotePropertyValue 'Same captured screens; one physical pixel rounding tolerance; repeated prose can have small but real changes'
        foreach ($case in $review.cases) {
            $case | Add-Member -NotePropertyName originalVisual -NotePropertyValue $case.visual
            $case.visual = Get-ReaderVisualReview (Join-Path $reviewDirectory $case.kind)
            $case.passed = $case.visual.passed -and -not $case.details
        }
        $review.status = if (@($review.cases | Where-Object { -not $_.passed }).Count) { 'failed' } else { 'passed' }
        $review | Add-Member -NotePropertyName reviewedAt -NotePropertyValue (Get-Date -Format o)
        $review | ConvertTo-Json -Depth 10 | Set-Content (Join-Path $reviewDirectory 'receipt-reviewed.json') -Encoding UTF8
        Write-Output "Captured-screen review: $($review.status), $(@($review.cases | Where-Object { $_.passed }).Count)/$($review.cases.Count) passed"
    } finally { Restore-ComicEnvironment $saved }
    if ($review.status -ne 'passed') { exit 1 }
    exit 0
}

try {
    $avd = (& $adb -s $device emu avd name | Select-Object -First 1).Trim()
    if ($avd -ne 'ShenRead_Phone_API36') { throw 'Unexpected emulator' }
    Assert-RestartDeviceIdle
    $receipt.avd = $avd
    $apk = Join-Path (Get-Location) 'app/build/outputs/apk/debug/app-debug.apk'
    $receipt.apkSha256 = (Get-FileHash $apk -Algorithm SHA256).Hash
    $receipt.installedApkSha256 = Get-InstalledRestartHash
    if ($receipt.apkSha256 -ne $receipt.installedApkSha256) { throw 'Installed APK does not match current build' }
    Copy-Item -LiteralPath $apk -Destination (Join-Path $directory 'tested-app-debug.apk')
    $handwriting = (& $adb -s $device shell settings get secure stylus_handwriting_enabled).Trim()
    Invoke-RestartTool $adb @('-s', $device, 'shell', 'settings', 'put', 'secure', 'stylus_handwriting_enabled', '0') 'handwriting-disable.log'
    $env:MAESTRO_CLI_NO_ANALYTICS = '1'
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    Add-Type -AssemblyName System.Drawing
    Initialize-ReaderPixelReview
    foreach ($kind in $Kinds.Split(',')) {
        Assert-RestartDeviceIdle
        if ((Get-InstalledRestartHash) -ne $receipt.apkSha256) { throw 'Another task replaced the installed APK' }
        $fixture = Join-Path $FixtureDirectory "$kind.epub"
        $zip = [IO.Compression.ZipFile]::OpenRead([IO.Path]::GetFullPath($fixture))
        try {
            $reader = [IO.StreamReader]::new($zip.GetEntry('OPS/book.opf').Open(), [Text.Encoding]::UTF8)
            try { [xml]$package = $reader.ReadToEnd() } finally { $reader.Dispose() }
            $bookTitle = $package.SelectSingleNode('//*[local-name()="metadata"]/*[local-name()="title"]').InnerText
        } finally { $zip.Dispose() }
        $file = "EpubExperience-$run-$kind.epub"
        $remote = "/sdcard/Download/$file"
        Invoke-RestartTool $adb @('-s', $device, 'push', $fixture, $remote) "$kind-push.log"
        Invoke-RestartTool $adb @('-s', $device, 'shell', 'am', 'broadcast', '-a', 'android.intent.action.MEDIA_SCANNER_SCAN_FILE', '-d', "file://$remote") "$kind-scan.log"
        $vertical = $kind -in @('japanese', 'classical')
        $forward = if ($vertical) { '10%,50%' } else { '90%,50%' }
        $backward = if ($vertical) { '90%,50%' } else { '10%,50%' }
        $caseDirectory = Join-Path $directory $kind
        New-Item -ItemType Directory -Force -Path $caseDirectory | Out-Null
        $arguments = @('test', '--device', $device, '--no-ansi', '--format', 'JUNIT', '--output', (Join-Path $caseDirectory 'junit.xml'),
            '--test-output-dir', $caseDirectory, '-e', 'APP_ID=io.shenread.app.debug', '-e', "FIXTURE_FILE=$file",
            '-e', "BOOK_TITLE=$bookTitle", '-e', "FORWARD_POINT=$forward", '-e', "BACKWARD_POINT=$backward",
            '-e', 'EVIDENCE_PREFIX=reader', '.maestro/epub-reading-restart.yaml')
        $preference = $ErrorActionPreference
        try {
            $ErrorActionPreference = 'Continue'
            & $Maestro @arguments > (Join-Path $caseDirectory 'maestro.log') 2>&1
            $code = $LASTEXITCODE
        } finally { $ErrorActionPreference = $preference }
        if ((Get-InstalledRestartHash) -ne $receipt.apkSha256) { throw 'The APK was replaced while this case was running' }
        [xml]$junit = Get-Content -LiteralPath (Join-Path $caseDirectory 'junit.xml') -Raw -Encoding UTF8
        $tests = @($junit.SelectNodes('//testcase'))
        $problems = @($junit.SelectNodes('//failure|//error|//skipped'))
        $passed = $code -eq 0 -and $tests.Count -eq 1 -and $problems.Count -eq 0
        $visual = $null
        if ($passed) {
            $visual = Get-ReaderVisualReview $caseDirectory
            $passed = $visual.passed
        }
        $receipt.cases += @{ kind = $kind; passed = $passed; visual = $visual; fixtureSha256 = (Get-FileHash $fixture -Algorithm SHA256).Hash; details = $problems.InnerText }
        Invoke-RestartTool $adb @('-s', $device, 'shell', 'rm', $remote) "$kind-cleanup.log"
        $remote = $null
    }
    $receipt.status = if (@($receipt.cases | Where-Object { -not $_.passed }).Count) { 'failed' } else { 'passed' }
} catch {
    $receipt.status = 'blocked'
    $receipt.failure = $_.Exception.Message
} finally {
    if ($remote) { & $adb -s $device shell rm $remote > (Join-Path $directory 'cleanup.log') 2>&1 }
    if ($null -ne $handwriting) {
        if ($handwriting -eq 'null') { & $adb -s $device shell settings delete secure stylus_handwriting_enabled > (Join-Path $directory 'handwriting-restore.log') 2>&1 }
        else { & $adb -s $device shell settings put secure stylus_handwriting_enabled $handwriting > (Join-Path $directory 'handwriting-restore.log') 2>&1 }
        $receipt.handwritingRestored = (& $adb -s $device shell settings get secure stylus_handwriting_enabled).Trim() -eq $handwriting
    }
    $receipt.completedAt = Get-Date -Format o
    $receipt | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $directory 'receipt.json') -Encoding UTF8
    Restore-ComicEnvironment $saved
    $env:MAESTRO_CLI_NO_ANALYTICS = $analytics
}
Write-Output "EPUB restart: $($receipt.status), $(@($receipt.cases | Where-Object { $_.passed }).Count)/$($receipt.cases.Count) passed"
Write-Output "Artifacts: $directory"
if ($receipt.failure) { Write-Output $receipt.failure }
if ($receipt.status -ne 'passed') { exit 1 }
