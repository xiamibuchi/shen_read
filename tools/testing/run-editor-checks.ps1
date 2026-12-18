param(
    [ValidateSet('Unit', 'Build', 'Format', 'Quality', 'Device', 'Pinyin', 'Symbols')]
    [string]$Stage = 'Build'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'editor' $env:DEV_ARTIFACT_DIR
New-Item -ItemType Directory -Force -Path $artifactDirectory | Out-Null
$temporaryDirectory = if ($env:DEV_TMP_DIR) { $env:DEV_TMP_DIR } else { Join-Path $artifactDirectory 'tmp' }
New-Item -ItemType Directory -Force -Path $temporaryDirectory | Out-Null
$log = Join-Path $artifactDirectory "$Stage.log"
[string[]]$targets = @(switch ($Stage) {
    'Unit' { ':core:editor:testDebugUnitTest' }
    'Build' { ':feature:source:compileDebugKotlin'; ':feature:replace:compileDebugKotlin'; ':app:assembleDebug'; ':app:testDebugUnitTest'; '--tests'; 'io.shenread.architecture.*' }
    'Format' { ':core:editor:spotlessApply'; ':feature:source:spotlessApply'; ':feature:replace:spotlessApply'; ':app:spotlessApply' }
    'Quality' { ':core:editor:spotlessCheck'; ':core:editor:detekt'; ':feature:source:spotlessCheck'; ':feature:source:detekt'; ':feature:replace:spotlessCheck'; ':feature:replace:detekt'; ':app:spotlessCheck' }
    'Device' { ':app:connectedDebugAndroidTest'; '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.CodeEditorWorkflowTest' }
    'Pinyin' { ':app:connectedDebugAndroidTest'; '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.CodeEditorWorkflowTest#realPinyinCompositionCanBeEditedAndCommitted' }
    'Symbols' { ':core:data:kspDebugKotlin'; '--rerun'; ':core:lan:kspDebugKotlin'; '--rerun'; '--no-build-cache' }
})
if ($Stage -in @('Format', 'Quality')) {
    $init = Join-Path $temporaryDirectory 'editor-quality.gradle'
    @'
gradle.projectsEvaluated {
    allprojects { p ->
        if (p.path == ':feature:source' || p.path == ':feature:replace' || p.path == ':app') {
            def selected = p.fileTree('src') {
                include '**/SourceEditorFields.kt', '**/SourceEditorCompletions.kt', '**/SourceDraftDebugPanel.kt',
                    '**/SourceScreen.kt', '**/SourceToolsDialogs.kt', '**/SubscriptionEditing.kt',
                    '**/SubscriptionEditorLanguages.kt', '**/ReplaceScreen.kt', '**/CodeEditorWorkflowTest.kt'
            }
            p.tasks.matching { it.name == 'spotlessKotlin' }.configureEach { setTarget(selected) }
            p.tasks.matching { it.name == 'spotlessKotlinGradle' }.configureEach { setTarget([]) }
            p.tasks.matching { it.name == 'detekt' }.configureEach { setSource(selected) }
        }
    }
}
'@ | Set-Content -LiteralPath $init -Encoding utf8
    $targets += @('--init-script', $init)
}
if ($Stage -eq 'Unit') {
    Push-Location core/editor/web
    try { & corepack pnpm test *> $log; $status = $LASTEXITCODE } finally { Pop-Location }
    if ($status -ne 0) { Get-Content $log -Tail 35; exit $status }
}
$targets += @('-Pksp.incremental=false', '--no-configuration-cache', '--console=plain')
& ./gradlew.bat @targets *>> $log
$status = $LASTEXITCODE
if ($Stage -in @('Device', 'Pinyin')) {
    $reports = 'app/build/outputs/androidTest-results/connected/debug'
    if (Test-Path -LiteralPath $reports) { Copy-Item -LiteralPath $reports -Destination (Join-Path $artifactDirectory 'device-reports') -Recurse -Force }
    & (Resolve-TestingAdb) -s emulator-5554 pull /data/local/tmp/shenread-editor-captures/editor-json.png (Join-Path $artifactDirectory 'editor-json.png') 2>&1 | Out-Null
    & (Resolve-TestingAdb) -s emulator-5554 pull /data/local/tmp/shenread-editor-captures/editor-pinyin.png (Join-Path $artifactDirectory 'editor-pinyin.png') 2>&1 | Out-Null
}
Select-String -LiteralPath $log -Pattern '^e: ', 'BUILD SUCCESSFUL', 'BUILD FAILED', 'Execution failed', '\.kt:[0-9]+:[0-9]+:' | Select-Object -Last 35 | ForEach-Object { $_.Line }
[ordered]@{source=(Get-Location).Path; commit=(& git rev-parse HEAD); includesUncommittedChanges=$true; command=@('./gradlew.bat')+$targets; exitCode=$status; retention='Keep reports and failures for diagnosis.'} | ConvertTo-Json -Depth 4 | Set-Content (Join-Path $artifactDirectory 'verification.json') -Encoding utf8
Write-Output "Log: $log"
exit $status
