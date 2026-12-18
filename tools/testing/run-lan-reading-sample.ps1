param(
    [string]$Adb = '',
    [string]$Device = "emulator-5554",
    [switch]$Install
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
$workspace = (Resolve-Path (Join-Path $PSScriptRoot "../..")).Path
$temporary = Join-Path $workspace "tmp"
New-Item -ItemType Directory -Force -Path $temporary | Out-Null
if ($Install) {
    foreach ($apk in @("app/build/outputs/apk/debug/app-debug.apk", "app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk")) {
        & $Adb -s $Device install -r (Join-Path $workspace $apk)
        if ($LASTEXITCODE -ne 0) { throw "安装失败：$apk，请先构建 Debug APK 与测试 APK" }
    }
}
$log = Join-Path $temporary "lan-reading-sample-$Device.log"
$lines = & $Adb -s $Device shell am instrument -w -r -e class io.shenread.app.LanReadingWorkflowTest io.shenread.app.debug.test/io.shenread.app.HiltTestRunner 2>&1
$lines | Set-Content -LiteralPath $log -Encoding utf8
$result = $lines -join [Environment]::NewLine
$passed = [regex]::Match($result, 'OK \((\d+) tests?\)')
if ($LASTEXITCODE -ne 0 -or -not $passed.Success -or $result -match 'FAILURES!!!|INSTRUMENTATION_FAILED') {
    throw "局域网阅读样板验收失败，请查看 $log"
}
$testCount = [int]$passed.Groups[1].Value
$api = (& $Adb -s $Device shell getprop ro.build.version.sdk).Trim()
$receipt = @{
    completedAt = (Get-Date -Format o)
    device = $Device
    androidApi = $api
    tests = $testCount
    transport = "HTTP with pairing"
    checks = @("TXT stale-base rejection and reader ownership", "EPUB original text-anchor round trip", "Android HTTP persistent pairing, rename and revocation", "Settings starts and stops the actual foreground service")
    limitations = @("HTTP test maps the phone hostname to loopback", "Real LAN DNS and DHCP address changes are not validated by this test", "No automatic progress sync, source management or file transfer yet")
}
$receiptPath = Join-Path $temporary "lan-reading-sample-$Device-receipt.json"
$receipt | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $receiptPath -Encoding utf8
Write-Host "局域网阅读样板 $testCount 项通过。回执：$receiptPath"
