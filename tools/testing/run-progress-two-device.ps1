param(
    [string]$Adb = '',
    [string]$First = "emulator-5554",
    [string]$Second = "emulator-5556",
    [string]$Control = "http://127.0.0.1:18991/__control",
    [string]$Endpoint = "http://10.0.2.2:18991/dav/"
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
New-Item -ItemType Directory -Force -Path 'tmp' | Out-Null
function Mode([string]$value) {
    Invoke-RestMethod -Method Post -Uri $Control -ContentType "application/json" -Body (ConvertTo-Json @{mode=$value}) | Out-Null
}
function Stage([string]$device, [string]$stage, [string[]]$extraArgs = @()) {
    $adbArgs = @("-s", $device, "shell", "am", "instrument", "-w", "-r",
        "-e", "class", "io.shenread.app.WebDavProgressWorkflowTest#twoDeviceStage",
        "-e", "syncStage", $stage) + $extraArgs + @("io.shenread.app.debug.test/io.shenread.app.HiltTestRunner")
    $result = & $Adb @adbArgs 2>&1
    $result | Set-Content "tmp/progress-$device-$stage.log"
    if (($result -join "`n") -notmatch "OK \(1 test\)") {
        throw "Stage failed: $device / $stage. See tmp/progress-$device-$stage.log"
    }
    Write-Output "$device / $stage passed"
}
Mode "normal"
Stage $First "init" @("-e", "syncEndpoint", $Endpoint, "-e", "syncDevice", "Phone")
Stage $Second "init" @("-e", "syncEndpoint", $Endpoint, "-e", "syncDevice", "Tablet")
Stage $Second "baseline"
Stage $First "baseline"
Mode "offline"
Stage $First "offline" @("-e", "syncOffset", "900")
Stage $Second "offline" @("-e", "syncOffset", "10")
Mode "normal"
Stage $First "retry"
Stage $Second "retry"
Stage $First "conflict"
Stage $Second "adopt"
Mode "dropPut"
Stage $First "lostAck"
Mode "normal"
Stage $First "automatic"
Stage $Second "adopt" @("-e", "syncOffset", "55")
Stage $First "history"
Stage $Second "adopt" @("-e", "syncOffset", "900")
Mode "weakEtag"
Stage $Second "refusal"
Mode "preconditionOnce"
Stage $Second "rejectRetry"
Mode "normal"
Stage $Second "retry"
Stage $First "adopt" @("-e", "syncOffset", "66")
Stage $First "stale"
Stage $First "atomic"
Stage $Second "adopt" @("-e", "syncOffset", "71")
Stage $First "pause"
Stage $Second "pause"
$receipt = Invoke-RestMethod -Uri $Control
$receipt | ConvertTo-Json -Depth 15 | Set-Content tmp/progress-two-device-receipt.json
Write-Output "Two-device workflow completed. Receipt: tmp/progress-two-device-receipt.json"
