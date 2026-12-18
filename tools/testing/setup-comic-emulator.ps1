param(
    [string]$ToolsRoot = '',
    [string]$Name = 'ShenRead_Phone_API36',
    [ValidateRange(5554, 5584)][int]$Port = 5554,
    [switch]$Start,
    [switch]$ShowWindow,
    [ValidateSet('swiftshader', 'auto', 'host')][string]$Gpu = 'swiftshader'
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
. (Join-Path $PSScriptRoot 'comic-environment.ps1')
if ($Name -notmatch '^[A-Za-z0-9_-]+$' -or $Port % 2 -ne 0) { throw 'Use an ASCII AVD name and an even emulator port' }
if (-not $ToolsRoot) { $ToolsRoot = Get-ComicToolsRoot }
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$root = [IO.Path]::GetFullPath($ToolsRoot)
$downloads = Join-Path $root 'downloads'
New-Item -ItemType Directory -Path $root, $downloads -Force | Out-Null
$log = Join-Path $root 'setup.log'
$configuration = [PSCustomObject]@{ Root = $root; Sdk = (Join-Path $root 'sdk'); Java = (Join-Path $root 'jdk'); Node = (Join-Path $root 'node') }
$saved = Set-ComicEnvironment $configuration

function Copy-ToolIfMissing([string]$Source, [string]$Destination, [string]$Expected) {
    if (Test-Path -LiteralPath (Join-Path $Destination $Expected)) { return }
    if (-not (Test-Path -LiteralPath $Source)) { return }
    New-Item -ItemType Directory -Path (Split-Path $Destination) -Force | Out-Null
    Copy-Item -LiteralPath $Source -Destination $Destination -Recurse
}

function Invoke-SetupTool([string]$Executable, [string[]]$ToolArguments, [string]$InputText = '') {
    $previousPreference = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        if ($InputText) { $InputText | & $Executable @ToolArguments *>> $log }
        else { & $Executable @ToolArguments *>> $log }
        $toolStatus = $LASTEXITCODE
    } finally { $ErrorActionPreference = $previousPreference }
    if ($toolStatus -ne 0) { throw "Tool failed($toolStatus): $Executable; log: $log" }
}

try {
    $temporaryJdk = Get-ChildItem (Join-Path $workspace 'tmp/comic-jdk21') -Directory -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($temporaryJdk) { Copy-ToolIfMissing $temporaryJdk.FullName $configuration.Java 'bin/java.exe' }
    if (-not (Test-Path -LiteralPath (Join-Path $configuration.Java 'bin/java.exe'))) {
        throw 'JDK 21 is required in ToolsRoot/jdk; system Java settings are not changed'
    }
    foreach ($entry in @(
        @('cmdline-tools', 'latest', 'tmp/comic-sdk-tools/cmdline-tools', 'bin/sdkmanager.bat'),
        @('platforms', 'android-37.2', 'tmp/comic-sdk/platforms/android-37.2-2', 'package.xml'),
        @('build-tools', '36.0.0', 'tmp/comic-sdk/build-tools/36.0.0', 'source.properties'),
        @('', 'platform-tools', 'tmp/comic-sdk/platform-tools', 'adb.exe'),
        @('', 'licenses', 'tmp/comic-sdk/licenses', 'android-sdk-license')
    )) {
        $destination = Join-Path $configuration.Sdk ($entry[0] + '/' + $entry[1]).TrimStart('/')
        Copy-ToolIfMissing (Join-Path $workspace $entry[2]) $destination $entry[3]
    }
    $manager = Join-Path $configuration.Sdk 'cmdline-tools/latest/bin/sdkmanager.bat'
    if (-not (Test-Path -LiteralPath $manager)) { throw 'Android command-line tools are missing; install them using Android Studio SDK Manager' }
    if (-not (Test-Path -LiteralPath (Join-Path $configuration.Node 'node.exe'))) {
        $index = Invoke-RestMethod -Uri 'https://nodejs.org/dist/index.json'
        $node = $index | Where-Object { $_.version -like 'v24.*' -and $_.lts } | Select-Object -First 1
        if (-not $node) { throw 'Node 24 LTS release not found' }
        $nodeArchiveName = "node-$($node.version)-win-x64"
        $archive = Join-Path $downloads "$nodeArchiveName.zip"
        $sums = Invoke-RestMethod -Uri "https://nodejs.org/dist/$($node.version)/SHASUMS256.txt"
        $expected = ($sums -split "`n" | Where-Object { $_ -match ('\s+' + [regex]::Escape("$nodeArchiveName.zip") + '\s*$') }).Trim().Split(' ')[0]
        if (-not $expected -or $expected -notmatch '^[0-9a-f]{64}$') { throw 'Node official SHA256 not found' }
        if (-not (Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expected) {
            Invoke-WebRequest -Uri "https://nodejs.org/dist/$($node.version)/$nodeArchiveName.zip" -OutFile $archive -UseBasicParsing
        }
        if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $expected) { throw 'Node SHA256 mismatch' }
        Expand-Archive -LiteralPath $archive -DestinationPath $downloads -Force
        Copy-ToolIfMissing (Join-Path $downloads $nodeArchiveName) $configuration.Node 'node.exe'
    }
    $androidCli = Join-Path $configuration.Sdk 'cmdline-tools/latest/bin/android.exe'
    foreach ($package in @('emulator', 'system-images/android-36/google_apis/x86_64', 'platforms/android-37.2', 'build-tools/36.0.0', 'platform-tools')) {
        $marker = if ($package -eq 'emulator') { 'emulator/emulator.exe' }
            elseif ($package -eq 'platform-tools') { 'platform-tools/adb.exe' }
            else { "$package/package.xml" }
        if (Test-Path -LiteralPath (Join-Path $configuration.Sdk $marker)) { continue }
        if (-not (Test-Path -LiteralPath $androidCli)) { throw 'Android CLI is missing; install the current Android command-line tools using Android Studio' }
        Invoke-SetupTool $androidCli @("--sdk=$($configuration.Sdk)", 'sdk', 'install', $package)
    }
    if (-not (Test-Path -LiteralPath (Join-Path $configuration.Sdk 'system-images/android-36/google_apis/x86_64/package.xml'))) {
        throw "API 36 system image is missing; log: $log"
    }
    $avdRoot = if ($env:ANDROID_AVD_HOME) { $env:ANDROID_AVD_HOME } else { Join-Path ([Environment]::GetFolderPath('UserProfile')) '.android/avd' }
    $avdIni = Join-Path $avdRoot "$Name.ini"
    if (-not (Test-Path -LiteralPath $avdIni)) {
        Invoke-SetupTool (Join-Path $configuration.Sdk 'cmdline-tools/latest/bin/avdmanager.bat') @('create', 'avd', '--name', $Name, '--package', 'system-images;android-36;google_apis;x86_64', '--device', 'pixel_8') 'no'
    }
    $adb = Join-Path $configuration.Sdk 'platform-tools/adb.exe'
    $serial = "emulator-$Port"
    Invoke-SetupTool $adb @('start-server')
    if ($Start) {
        $devices = & $adb devices
        if (@($devices | Where-Object { $_ -match "^$serial\s+device$" }).Count) {
            $running = & $adb -s $serial emu avd name
            if ($running[0].Trim() -ne $Name) { throw "$serial is used by another AVD; it will not be stopped or replaced" }
        } else {
            $arguments = @('-avd', $Name, '-port', "$Port", '-memory', '4096', '-cores', '4', '-gpu', $Gpu, '-no-audio', '-no-boot-anim', '-no-snapshot')
            if (-not $ShowWindow) { $arguments += '-no-window' }
            $process = Start-Process -FilePath (Join-Path $configuration.Sdk 'emulator/emulator.exe') -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $root 'emulator.stdout.log') -RedirectStandardError (Join-Path $root 'emulator.stderr.log')
            $deadline = [DateTime]::UtcNow.AddMinutes(5)
            do {
                Start-Sleep -Seconds 2
                $previousPreference = $ErrorActionPreference
                try {
                    $ErrorActionPreference = 'Continue'
                    $booted = & $adb -s $serial shell getprop sys.boot_completed 2>> $log
                } finally { $ErrorActionPreference = $previousPreference }
                if ([DateTime]::UtcNow -ge $deadline) { throw "Emulator boot timed out; log: $root/emulator.stderr.log" }
                if ($process.HasExited -and $process.ExitCode -ne 0) { throw "Emulator failed to start: $root/emulator.stderr.log" }
            } while (($booted -join '').Trim() -ne '1')
        }
        [ordered]@{ name = $Name; serial = $serial; sdk = $configuration.Sdk; java = $configuration.Java; node = $configuration.Node } |
            ConvertTo-Json | Set-Content -LiteralPath (Join-Path $root 'device.json') -Encoding UTF8
        Write-Output "Emulator ready: $Name ($serial)"
    }
    Write-Output "Tools: $root"
} finally { Restore-ComicEnvironment $saved }
