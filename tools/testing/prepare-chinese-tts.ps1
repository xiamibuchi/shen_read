param([string]$Device = 'emulator-5554', [string]$Adb = '')
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'chinese-tts' $env:DEV_ARTIFACT_DIR
$temporaryDirectory = if ($env:DEV_TMP_DIR) { $env:DEV_TMP_DIR } else { Join-Path $artifactDirectory 'tmp' }
$storageRoot = Get-TestingStorageRoot
if (-not $storageRoot) { $storageRoot = $artifactDirectory }
New-Item -ItemType Directory -Force -Path $artifactDirectory, $temporaryDirectory | Out-Null
$version = '2.0.2'
$name = "sherpa-onnx-$version-x86_64-zho-tts-engine-matcha-icefall-zh-baker.apk"
$url = "https://huggingface.co/csukuangfj2/sherpa-onnx-apk/resolve/main/tts-engine-new/$version/$name"
$base = Join-Path $storageRoot "downloads/sherpa-onnx-tts/$version/android-x86_64"
$cached = if (Test-Path -LiteralPath $base) {
    Get-ChildItem -LiteralPath $base -Filter $name -Recurse -File | Where-Object {
        (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() -eq $_.Directory.Name
    } | Select-Object -First 1
}
if ($cached) {
    $apk = $cached.FullName
} else {
    $download = Join-Path $temporaryDirectory $name
    & curl.exe -L --fail --retry 2 --connect-timeout 20 --max-time 300 --silent --show-error --output $download $url
    if ($LASTEXITCODE -ne 0) { throw 'TTS APK download failed.' }
    $digest = (Get-FileHash -LiteralPath $download -Algorithm SHA256).Hash.ToLowerInvariant()
    $destination = Join-Path $base $digest
    New-Item -ItemType Directory -Path $destination -Force | Out-Null
    $apk = Join-Path $destination $name
    Move-Item -LiteralPath $download -Destination $apk
}
$digest = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
& $Adb -s $Device install -r $apk
$status = $LASTEXITCODE
[ordered]@{
    source = $url; documentation = 'https://k2-fsa.github.io/sherpa/onnx/tts/apk-engine.html'
    sha256 = $digest; apk = $apk; device = $Device; exitCode = $status
    retention = 'Keep verified APK for repeatable voice acceptance; installed only on the named emulator.'
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $artifactDirectory 'chinese-tts-engine.json') -Encoding utf8
exit $status
