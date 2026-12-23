#requires -Version 5.1
param(
    [Parameter(Mandatory = $true)][string]$InputFile,
    [string]$OutputDirectory = "tmp/book-source-cleanup",
    [string]$SkipCheckedFrom,
    [ValidateRange(1, 32)][int]$Workers = 12,
    [ValidateRange(3, 120)][int]$TimeoutSeconds = 8
)

$ErrorActionPreference = 'Stop'
$inputPath = (Resolve-Path -LiteralPath $InputFile).Path
$outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
$previousPath = if ($SkipCheckedFrom) { (Resolve-Path -LiteralPath $SkipCheckedFrom).Path }
$settings = @{
    SOURCE_CLEANUP_INPUT = $inputPath
    SOURCE_CLEANUP_OUTPUT = $outputPath
    SOURCE_CLEANUP_SKIP_FROM = $previousPath
    SOURCE_CLEANUP_WORKERS = [string]$Workers
    SOURCE_CLEANUP_TIMEOUT = [string]$TimeoutSeconds
}
$previous = @{}
Push-Location (Join-Path $PSScriptRoot '..')
try {
    foreach ($key in $settings.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
        [Environment]::SetEnvironmentVariable($key, $settings[$key], 'Process')
    }
    & .\gradlew.bat :core:data:testDebugUnitTest --tests '*SourceBackupCleanupRunTest' --rerun --console plain
    if ($LASTEXITCODE -ne 0) { throw "Source cleanup failed (Gradle exit $LASTEXITCODE)." }
    $summary = Join-Path $outputPath 'summary.json'
    if (!(Test-Path -LiteralPath $summary -PathType Leaf)) { throw "Source cleanup did not produce a summary." }
    Get-Content -LiteralPath $summary -Raw -Encoding UTF8
    Write-Output $outputPath
}
finally {
    foreach ($key in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($key, $previous[$key], 'Process')
    }
    Pop-Location
}

