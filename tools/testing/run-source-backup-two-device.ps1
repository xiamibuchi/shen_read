param(
    [string]$Adb = '',
    [string]$First = "emulator-5554",
    [string]$Second = "emulator-5556",
    [string]$Endpoint = "http://10.0.2.2:18991/dav/"
)
$ErrorActionPreference = "Stop"
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
New-Item -ItemType Directory -Force -Path 'tmp' | Out-Null
function Stage([string]$device, [string]$stage, [string[]]$extraArgs = @()) {
    $argsList = @("-s",$device,"shell","am","instrument","-w","-r",
        "-e","class","io.shenread.core.data.repository.SourceBackupRepositoryTest#webDavTwoDeviceStage",
        "-e","sourceStage",$stage,"-e","sourceEndpoint",$Endpoint) + $extraArgs +
        @("io.shenread.core.data.test/androidx.test.runner.AndroidJUnitRunner")
    $lines = & $Adb @argsList 2>&1
    $lines | Set-Content "tmp/source-backup-$device-$stage.log"
    $text = $lines -join [Environment]::NewLine
    if (-not $text.Contains("OK (1 test)")) { throw "书源双设备阶段失败：$device / $stage，查看 tmp/source-backup-$device-$stage.log" }
    Write-Host "$device / $stage passed"
    return $text
}
$uploaded = Stage $First "upload"
if ($uploaded -notmatch "source_archive_id=([a-f0-9-]{36})") { throw "缺少上传备份标识回执" }
$archiveId = $Matches[1]
Stage $Second "restore" @("-e","sourceArchiveId",$archiveId) | Out-Null
@{first=$First;second=$Second;archiveId=$archiveId;completedAt=(Get-Date -Format o)} |
    ConvertTo-Json | Set-Content "tmp/source-backup-two-device-receipt.json"
Write-Host "书源双设备上传与恢复验收完成"
