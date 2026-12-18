param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$ToolsDirectory = '',
    [string]$DownloadDirectory = ''
)
$ErrorActionPreference = 'Stop'
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
. (Join-Path $PSScriptRoot 'storage.ps1')
$version = '2.12.1'
$sha256 = '54dbb0716425626604973cbb374c585ca30272375d9ce15177a1152765ddd9d7'
$bytes = 349832427L
if (-not $ToolsDirectory) { $ToolsDirectory = Get-MaestroToolsDirectory $workspace }
$storage = Get-TestingStorageRoot
if (-not $DownloadDirectory) {
    $DownloadDirectory = if ($storage) { Join-Path $storage "downloads/maestro/$version/$sha256" } else { Join-Path $ToolsDirectory 'downloads' }
}
$archive = Join-Path $DownloadDirectory "maestro-$version.zip"
$destination = Join-Path $toolsDirectory $version
New-Item -ItemType Directory -Force -Path $toolsDirectory | Out-Null
New-Item -ItemType Directory -Force -Path $DownloadDirectory | Out-Null
$installLock = $null
$deadline = [DateTime]::UtcNow.AddMinutes(20)
while (-not $installLock) {
    try { $installLock = [IO.File]::Open((Join-Path $toolsDirectory '.install.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None) }
    catch [IO.IOException] {
        if ([DateTime]::UtcNow -ge $deadline) { throw '等待 Maestro 安装锁超时' }
        Start-Sleep -Milliseconds 200
    }
}
try {
if (-not (Test-Path -LiteralPath $archive) -or (Get-FileHash $archive -Algorithm SHA256).Hash -ne $sha256) {
    $partial = $archive + '-' + [guid]::NewGuid().ToString('N') + '.partial'
    $chunk = $partial + '.chunk'
    try {
        $output = [IO.File]::Open($partial, [IO.FileMode]::CreateNew)
        try {
            for ([long]$offset = 0; $offset -lt $bytes; $offset += 8MB) {
                $end = [Math]::Min($offset + 8MB - 1, $bytes - 1)
                & curl.exe --http1.1 -fL --connect-timeout 20 --max-time 120 --retry 2 --speed-time 20 --speed-limit 1024 --silent --show-error --range "$offset-$end" "https://github.com/mobile-dev-inc/Maestro/releases/download/cli-$version/maestro.zip" -o $chunk
                if ($LASTEXITCODE -ne 0 -or (Get-Item -LiteralPath $chunk).Length -ne $end - $offset + 1) { throw "Maestro 分段下载失败：$offset-$end" }
                $inputFile = [IO.File]::OpenRead($chunk)
                try { $inputFile.CopyTo($output) } finally { $inputFile.Dispose() }
            }
        } finally { $output.Dispose() }
        if ((Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash -ne $sha256) { throw 'Maestro SHA-256 校验失败' }
        Move-Item -LiteralPath $partial -Destination $archive -Force
    } finally {
        foreach ($file in @($partial, $chunk)) { if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file -Force } }
    }
}
if ((Get-FileHash $archive -Algorithm SHA256).Hash -ne $sha256) {
    throw 'Maestro SHA-256 校验失败，请删除下载文件后重新安装'
}
$launcher = Join-Path $destination 'maestro/bin/maestro.bat'
if (-not (Test-Path -LiteralPath $launcher)) {
    Expand-Archive -LiteralPath $archive -DestinationPath $destination -Force
}
} finally { $installLock.Dispose() }
$originalJavaHome = $env:JAVA_HOME
$originalPath = $env:PATH
try {
    if ($JavaHome) {
        $env:JAVA_HOME = $JavaHome
        $env:PATH = "$JavaHome/bin;$env:PATH"
    }
    & $launcher --version
    if ($LASTEXITCODE -ne 0) { throw 'Maestro 启动失败，请检查 JDK 路径' }
} finally {
    $env:JAVA_HOME = $originalJavaHome
    $env:PATH = $originalPath
}
