param(
    [Parameter(Mandatory=$true)][string]$Plan,
    [switch]$Apply
)
$ErrorActionPreference = 'Stop'
$dictionaryRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..')).TrimEnd('\')
$dictionaryPlan = Get-Content -LiteralPath $Plan -Raw | ConvertFrom-Json
if ($dictionaryPlan.workspace.TrimEnd('\') -ne $dictionaryRoot) { throw '清理计划不属于当前工作区' }
$dictionaryData = Join-Path $dictionaryRoot 'dictionaries\data'
$dictionaryRelease = Join-Path $dictionaryRoot 'build\dictionaries\releases'
if ((Get-FileHash -LiteralPath (Join-Path $dictionaryData 'manifest.json') -Algorithm SHA256).Hash.ToLowerInvariant() -ne $dictionaryPlan.dataManifestSha256) { throw '维护数据已变化，须重新核验并生成计划' }
if ((Get-FileHash -LiteralPath $dictionaryPlan.sourceArchive -Algorithm SHA256).Hash.ToLowerInvariant() -ne $dictionaryPlan.sourceArchiveSha256) { throw '维护备份校验失败' }
$dictionaryTargets = @()
foreach ($dictionaryCandidate in $dictionaryPlan.candidates) {
    $dictionaryRel = $dictionaryCandidate.relativePath.Replace('/', '\')
    $dictionaryPath = [IO.Path]::GetFullPath((Join-Path $dictionaryRoot $dictionaryRel))
    if (-not $dictionaryPath.StartsWith($dictionaryRoot + '\', [StringComparison]::OrdinalIgnoreCase)) { throw "清理路径越界：$dictionaryPath" }
    if ($dictionaryPath.StartsWith($dictionaryData, [StringComparison]::OrdinalIgnoreCase) -or $dictionaryPath.StartsWith($dictionaryRelease, [StringComparison]::OrdinalIgnoreCase)) { throw "禁止清理最终数据：$dictionaryPath" }
    $dictionaryAllowed = $dictionaryRel -in @('build\dictionary-sources','build\dictionary-maintenance','build\dictionary-reports') -or $dictionaryRel -match '^build\\dictionaries\\[^\\]+$' -or $dictionaryRel -match '^tmp\\dictionary-[^\\]+\.(zip|gz)$'
    if (-not $dictionaryAllowed) { throw "不在词典清理白名单中：$dictionaryRel" }
    if (-not (Test-Path -LiteralPath $dictionaryPath)) { continue }
    $dictionaryItem = Get-Item -LiteralPath $dictionaryPath -Force
    if (($dictionaryItem.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw "目标是连接点：$dictionaryPath" }
    if ($dictionaryItem.PSIsContainer) {
        $dictionaryLinks = @(Get-ChildItem -LiteralPath $dictionaryPath -Recurse -Force -Attributes ReparsePoint)
        if ($dictionaryLinks.Count -gt 0) { throw "目标含连接点：$dictionaryPath" }
    }
    $dictionaryTargets += $dictionaryPath
}
if (-not $Apply) {
    [pscustomobject]@{validatedTargets=$dictionaryTargets.Count; plannedBytes=$dictionaryPlan.totalBytes; applied=$false} | ConvertTo-Json
    exit 0
}
foreach ($dictionaryPath in $dictionaryTargets) {
    Remove-Item -LiteralPath $dictionaryPath -Recurse -Force
}
$dictionaryReceipt = [ordered]@{
    applied=$true
    removedTargets=$dictionaryTargets.Count
    removedBytes=$dictionaryPlan.totalBytes
    keptData=$dictionaryData
    keptRelease=$dictionaryRelease
    sourceArchive=$dictionaryPlan.sourceArchive
    completedAt=(Get-Date).ToString('o')
}
$dictionaryReceipt | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $dictionaryRelease 'cleanup-receipt.json') -Encoding utf8
$dictionaryReceipt | ConvertTo-Json
