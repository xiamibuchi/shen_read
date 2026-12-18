function Get-TestingStorageRoot {
    if ($env:DEV_STORAGE_ROOT) { return [IO.Path]::GetFullPath($env:DEV_STORAGE_ROOT) }
    $configuration = Join-Path ([Environment]::GetFolderPath('UserProfile')) '.config/dev-storage/machine.json'
    if (Test-Path -LiteralPath $configuration) {
        $settings = Get-Content -LiteralPath $configuration -Raw | ConvertFrom-Json
        if ($settings.root) { return [IO.Path]::GetFullPath($settings.root) }
    }
    return $null
}

function Get-MaestroToolsDirectory([string]$Workspace) {
    $storage = Get-TestingStorageRoot
    if ($env:DEV_TOOL_DIR) { return Join-Path $env:DEV_TOOL_DIR 'maestro' }
    if ($storage) { return Join-Path $storage 'tools/maestro' }
    return Join-Path $Workspace 'tmp/maestro-tools'
}

function Get-MaestroExecutable([string]$Workspace, [string]$Version = '2.12.1') {
    $binary = if ($env:OS -eq 'Windows_NT') { 'maestro.bat' } else { 'maestro' }
    if ($env:MAESTRO_HOME) { return Join-Path $env:MAESTRO_HOME "bin/$binary" }
    $installed = Join-Path (Get-MaestroToolsDirectory $Workspace) "$Version/maestro/bin/$binary"
    if (Test-Path -LiteralPath $installed -PathType Leaf) { return $installed }
    $command = Get-Command $binary -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { return $command.Source }
    return $installed
}

function Resolve-TestingAdb([string]$Override = '') {
    if (-not $Override) { $Override = $env:ADB }
    if ($Override) {
        if (Test-Path -LiteralPath $Override -PathType Leaf) {
            return (Resolve-Path -LiteralPath $Override).Path
        }
        $command = Get-Command -Name $Override -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($command) { return $command.Source }
        throw "ADB override could not be found: $Override"
    }
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    if ($sdk) {
        $binary = if ($env:OS -eq 'Windows_NT') { 'adb.exe' } else { 'adb' }
        $candidate = Join-Path $sdk "platform-tools/$binary"
        if (Test-Path -LiteralPath $candidate -PathType Leaf) {
            return (Resolve-Path -LiteralPath $candidate).Path
        }
    }
    $command = Get-Command adb -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($command) { return $command.Source }
    throw 'ADB was not found. Install Android SDK Platform-Tools, then set ANDROID_HOME, add adb to PATH, or pass its path explicitly.'
}

function Get-TestingArtifactDirectory([string]$Workspace, [string]$Name, [string]$Override = '') {
    if ($Override) { return [IO.Path]::GetFullPath($Override) }
    if ($env:DEV_ARTIFACT_DIR) { return Join-Path $env:DEV_ARTIFACT_DIR "shen_read/$Name" }
    $storage = Get-TestingStorageRoot
    if ($storage) { return Join-Path $storage "artifacts/shen_read/$Name" }
    return Join-Path $Workspace "build/acceptance/$Name"
}
