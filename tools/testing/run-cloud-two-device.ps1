param(
    [Parameter(Mandatory=$true)][ValidateSet("ONEDRIVE","GOOGLE_DRIVE","DROPBOX")][string]$Provider,
    [string]$Adb = '',
    [string]$First = "emulator-5554",
    [string]$Second = "emulator-5556"
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
New-Item -ItemType Directory -Force -Path 'tmp' | Out-Null
function Stage([string]$device, [string]$stage, [string[]]$extraArgs = @()) {
    $adbArgs = @("-s", $device, "shell", "am", "instrument", "-w", "-r",
        "-e", "class", "io.shenread.app.WebDavProgressWorkflowTest#twoDeviceStage",
        "-e", "syncStage", $stage, "-e", "syncProvider", $Provider) + $extraArgs +
        @("io.shenread.app.debug.test/io.shenread.app.HiltTestRunner")
    $result = & $Adb @adbArgs 2>&1
    $result | Set-Content "tmp/cloud-$Provider-$device-$stage.log"
    $joined = $result -join [Environment]::NewLine
    if ($joined -notmatch "OK \(1 test\)") {
        throw "阶段失败：$device / $stage。查看 tmp/cloud-$Provider-$device-$stage.log"
    }
    Write-Host "$Provider / $device / $stage passed"
    return $joined
}
# Credentials are created only by the app native OAuth flow. No passwords or tokens are CLI arguments.
$firstReady = Stage $First "cloudReady"
$secondReady = Stage $Second "cloudReady"
$spacePattern = "cloud_space=([a-f0-9]{64})"
if ($firstReady -notmatch $spacePattern) { throw "第一台设备没有返回账号空间回执" }
$firstSpace = $Matches[1]
if ($secondReady -notmatch $spacePattern) { throw "第二台设备没有返回账号空间回执" }
if ($firstSpace -ne $Matches[1]) { throw "两台设备的云盘账号或应用登记不同，请连接同一同步空间" }
Stage $First "init" @("-e","syncDevice","Phone") | Out-Null
Stage $Second "init" @("-e","syncDevice","Tablet") | Out-Null
Stage $Second "baseline" | Out-Null
Stage $First "baseline" | Out-Null
# Queue both branches without sending; each following stage is a new app process.
Stage $First "queue" @("-e","syncOffset","900") | Out-Null
Stage $Second "queue" @("-e","syncOffset","10") | Out-Null
Stage $First "retry" | Out-Null
Stage $Second "retry" | Out-Null
Stage $First "conflict" | Out-Null
Stage $Second "adopt" | Out-Null
Stage $First "queue" @("-e","syncOffset","55") | Out-Null
Stage $First "automatic" | Out-Null
Stage $Second "adopt" @("-e","syncOffset","55") | Out-Null
Stage $First "history" | Out-Null
Stage $Second "adopt" @("-e","syncOffset","900") | Out-Null
Stage $First "pause" | Out-Null
Stage $Second "pause" | Out-Null
@{provider=$Provider;space=$firstSpace;first=$First;second=$Second;completedAt=(Get-Date -Format o)} |
    ConvertTo-Json | Set-Content "tmp/cloud-$Provider-live-receipt.json"
Write-Host "真实服务双设备验收完成：tmp/cloud-$Provider-live-receipt.json"
