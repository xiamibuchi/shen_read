. (Join-Path $PSScriptRoot 'storage.ps1')

function Get-ComicToolsRoot {
    $storage = Get-TestingStorageRoot
    if ($storage) { return Join-Path $storage 'tools/shenread-android' }
    return Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'ShenRead/AndroidTools'
}

function Get-ComicEnvironment([string]$SdkRoot = '', [string]$JavaHome = '', [string]$NodeHome = '') {
    $root = Get-ComicToolsRoot
    if (-not $SdkRoot) { $SdkRoot = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $root 'sdk' } }
    if (-not $JavaHome) { $JavaHome = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Join-Path $root 'jdk' } }
    if (-not $NodeHome) { $NodeHome = Join-Path $root 'node' }
    [PSCustomObject]@{ Root = $root; Sdk = $SdkRoot; Java = $JavaHome; Node = $NodeHome }
}

function Set-ComicEnvironment($Configuration) {
    $saved = @{}
    foreach ($name in @('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'PATH', 'GRADLE_USER_HOME', 'SHENREAD_COREPACK', 'MAESTRO_CLI_NO_ANALYTICS', 'MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED')) {
        $saved[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
    }
    $env:JAVA_HOME = $Configuration.Java
    $env:ANDROID_HOME = $Configuration.Sdk
    $env:ANDROID_SDK_ROOT = $Configuration.Sdk
    $env:SHENREAD_COREPACK = Join-Path $Configuration.Node 'corepack.cmd'
    $env:MAESTRO_CLI_NO_ANALYTICS = '1'
    $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = 'true'
    $env:PATH = "$($Configuration.Java)/bin;$($Configuration.Node);$($Configuration.Sdk)/platform-tools;$($Configuration.Sdk)/emulator;$($Configuration.Sdk)/cmdline-tools/latest/bin;$env:PATH"
    $storage = Get-TestingStorageRoot
    if (-not $env:GRADLE_USER_HOME -and $storage) {
        $gradle = Join-Path $storage 'tool-homes/gradle'
        if (Test-Path -LiteralPath $gradle) { $env:GRADLE_USER_HOME = $gradle }
    }
    return $saved
}

function Restore-ComicEnvironment($Saved) {
    foreach ($name in $Saved.Keys) { [Environment]::SetEnvironmentVariable($name, $Saved[$name], 'Process') }
}
