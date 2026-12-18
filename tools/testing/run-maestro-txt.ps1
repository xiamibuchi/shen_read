param(
    [string]$Device = "emulator-5554",
    [string]$Adb = '',
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$Maestro = "",
    [switch]$Build,
    [string]$OutputDirectory = ''
)
$ErrorActionPreference = "Stop"
$workspace = (Resolve-Path (Join-Path $PSScriptRoot "../..")).Path
. (Join-Path $PSScriptRoot 'storage.ps1')
$Adb = Resolve-TestingAdb $Adb
$runId = (Get-Date -Format "yyyyMMddHHmmss") + "-" + [guid]::NewGuid().ToString("N").Substring(0, 6)
$runDirectory = Join-Path (Get-TestingArtifactDirectory $workspace 'maestro-txt' $OutputDirectory) $runId
New-Item -ItemType Directory -Force -Path $runDirectory | Out-Null
$failure = $null
$passed = 0
$remoteFile = $null
$originalJavaHome = $env:JAVA_HOME
$originalPath = $env:PATH
$originalAnalytics = $env:MAESTRO_CLI_NO_ANALYTICS
$originalNotification = $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED

function Invoke-Logged([string]$Executable, [string[]]$Arguments, [string]$LogName) {
    $log = Join-Path $runDirectory $LogName
    & $Executable @Arguments > $log 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "$LogName 执行失败（退出码 $LASTEXITCODE），详情：$log"
    }
}

try {
    if ($JavaHome) {
        $env:JAVA_HOME = $JavaHome
        $env:PATH = "$JavaHome/bin;$env:PATH"
    }
    $env:PATH = "$(Split-Path $Adb);$env:PATH"
    $env:MAESTRO_CLI_NO_ANALYTICS = "1"
    $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = "true"
    if (-not $Maestro) {
        $Maestro = Get-MaestroExecutable $workspace
    }
    if (-not (Test-Path -LiteralPath $Maestro)) {
        throw "找不到 Maestro，请先运行 tools/testing/install-maestro.ps1，或传入 -Maestro"
    }
    Invoke-Logged $Adb @('-s', $Device, 'get-state') 'device.log'
    if ($Build) {
        Push-Location $workspace
        try {
            Invoke-Logged (Join-Path $workspace 'gradlew.bat') @(':app:assembleDebug', '--console=plain') 'build.log'
        } finally { Pop-Location }
    }
    $apkDirectory = Join-Path $workspace 'app/build/outputs/apk/debug'
    $metadata = Get-Content (Join-Path $apkDirectory 'output-metadata.json') -Raw | ConvertFrom-Json
    if ($metadata.applicationId -ne 'io.shenread.app.debug') {
        throw "APK 包名不符合验收目标：$($metadata.applicationId)"
    }
    $apk = Join-Path $apkDirectory 'app-debug.apk'
    Invoke-Logged $Adb @('-s', $Device, 'install', '-r', $apk) 'install.log'
    $title = "MaestroTXT-$runId"
    $fileName = "$title.txt"
    $fixture = Join-Path $runDirectory $fileName
    $body = [System.Text.StringBuilder]::new()
    [void]$body.AppendLine('第一章 验收样本')
    [void]$body.AppendLine("验收编号：$runId")
    [void]$body.AppendLine()
    for ($paragraph = 1; $paragraph -le 240; $paragraph++) {
        [void]$body.AppendLine("段落$paragraph：神羊阅读 TXT 自动验收。山间的清风吹过书页，读者沿着文字继续前行。这段固定正文用于验证分页、退出保存和重新打开后的阅读位置。每一段均带有序号，翻页后不应回到开头。")
        [void]$body.AppendLine()
    }
    [System.IO.File]::WriteAllText($fixture, $body.ToString().Replace("`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))
    $remoteFile = "/sdcard/Download/$fileName"
    Invoke-Logged $Adb @('-s', $Device, 'push', $fixture, $remoteFile) 'fixture-push.log'
    Invoke-Logged $Adb @('-s', $Device, 'shell', 'am', 'broadcast', '-a', 'android.intent.action.MEDIA_SCANNER_SCAN_FILE', '-d', "file://$remoteFile") 'fixture-scan.log'
    $reportPath = Join-Path $runDirectory 'junit.xml'
    $flow = Join-Path $workspace '.maestro/txt-reading.yaml'
    # 单独捕获退出码：即使命令失败也先解析 JUnit，输出真实失败步骤。
    & $Maestro test --device $Device --no-ansi --format JUNIT --output $reportPath --test-output-dir $runDirectory -e 'APP_ID=io.shenread.app.debug' -e "BOOK_TITLE=$title" -e "FIXTURE_FILE=$fileName" $flow > (Join-Path $runDirectory 'maestro.log') 2>&1
    $maestroExit = $LASTEXITCODE
    if (-not (Test-Path -LiteralPath $reportPath)) {
        throw "Maestro 未生成测试报告（退出码 $maestroExit），详情：$(Join-Path $runDirectory 'maestro.log')"
    }
    [xml]$report = Get-Content $reportPath -Raw
    $cases = @($report.SelectNodes('//testcase'))
    $failedCases = @($cases | Where-Object { $null -ne $_.SelectSingleNode('failure|error|skipped') })
    $passed = $cases.Count - $failedCases.Count
    if ($maestroExit -ne 0 -or $failedCases.Count -gt 0 -or $cases.Count -ne 1) {
        $messages = @($failedCases | ForEach-Object {
            $problem = $_.SelectSingleNode('failure|error|skipped')
            $detail = if ($problem.GetAttribute('message')) { $problem.GetAttribute('message') } else { $problem.InnerText }
            "$($_.name)：$detail"
        })
        $failure = if ($messages.Count) { $messages -join '；' } else { "Maestro 退出码 $maestroExit，测试数 $($cases.Count)" }
    }
    @{
        device = $Device
        applicationId = $metadata.applicationId
        apkSha256 = (Get-FileHash $apk -Algorithm SHA256).Hash
        fixtureFile = $fileName
        fixtureSha256 = (Get-FileHash $fixture -Algorithm SHA256).Hash
        passed = $passed
        failure = $failure
        completedAt = (Get-Date -Format o)
    } | ConvertTo-Json | Set-Content (Join-Path $runDirectory 'receipt.json') -Encoding utf8
} catch {
    $failure = $_.Exception.Message
} finally {
    if ($remoteFile) {
        & $Adb -s $Device shell rm $remoteFile > (Join-Path $runDirectory 'fixture-cleanup.log') 2>&1
    }
    $env:JAVA_HOME = $originalJavaHome
    $env:PATH = $originalPath
    $env:MAESTRO_CLI_NO_ANALYTICS = $originalAnalytics
    $env:MAESTRO_CLI_ANALYSIS_NOTIFICATION_DISABLED = $originalNotification
}
Write-Output "通过数：$passed/1"
if ($failure) {
    $failure = ($failure -replace '[\r\n]+', ' ').Trim()
    Write-Output "失败摘要：$failure"
    exit 1
}
Write-Output '失败摘要：无'
