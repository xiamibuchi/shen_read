param(
    [string]$Device = "emulator-5554",
    [string]$Adb = '',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Maestro = "",
    [string]$Ime = "com.android.inputmethod.latin/.LatinIME",
    [switch]$Build,
    [string]$OutputDirectory = ''
)
$ErrorActionPreference = 'Stop'
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
if (-not $Maestro) { $Maestro = Get-MaestroExecutable $workspace }
$OutputDirectory = Get-TestingArtifactDirectory $workspace 'maestro-source' $OutputDirectory
$originalJavaHome = $env:JAVA_HOME
$originalPath = $env:PATH
$originalAnalytics = $env:MAESTRO_CLI_NO_ANALYTICS
$originalNotification = $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED
try {
    if ($JavaHome) {
        $env:JAVA_HOME = $JavaHome
        $env:PATH = "$JavaHome/bin;$env:PATH"
    }
    $env:PATH = "$(Split-Path $Adb);$env:PATH"
    $env:MAESTRO_CLI_NO_ANALYTICS = '1'
    $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = 'true'
    $arguments = @('-3', (Join-Path $PSScriptRoot 'maestro_source.py'), '--device', $Device,
        '--adb', $Adb, '--maestro', $Maestro, '--ime', $Ime, '--output-dir', $OutputDirectory)
    if ($Build) { $arguments += '--build' }
    & py @arguments
    $result = $LASTEXITCODE
} finally {
    $env:JAVA_HOME = $originalJavaHome
    $env:PATH = $originalPath
    $env:MAESTRO_CLI_NO_ANALYTICS = $originalAnalytics
    $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = $originalNotification
}
exit $result
