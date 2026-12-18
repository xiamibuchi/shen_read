param(
    [ValidateSet('Unit', 'ReaderUnit', 'Compile', 'Build', 'Format', 'Quality', 'ReaderQuality', 'Device', 'ReaderDevice', 'ComicDevice')]
    [string]$Stage = 'Unit',
    [string]$Device = 'emulator-5554'
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'storage.ps1')
$workspace = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$artifactDirectory = Get-TestingArtifactDirectory $workspace 'lyrics' $env:DEV_ARTIFACT_DIR
New-Item -ItemType Directory -Force -Path $artifactDirectory | Out-Null
$env:ANDROID_SERIAL = $Device
$modules = @('core:model', 'core:data', 'core:datastore', 'feature:reader')
$targets = @(switch ($Stage) {
    'Unit' {
        ':core:model:test'; '--tests'; '*LrcLyricsTest'
        ':feature:reader:testDebugUnitTest'; '--tests'; '*MediaLyricsViewModelTest'
        '--tests'; '*ReaderComicControllerTest'
    }
    'Compile' { ':feature:reader:compileDebugKotlin'; ':feature:reader:compileDebugAndroidTestKotlin' }
    'ReaderUnit' { ':feature:reader:testDebugUnitTest' }
    'Build' { ':app:assembleDebug' }
    'Format' { $modules | ForEach-Object { ":${_}:spotlessApply" } }
    'Quality' { $modules | ForEach-Object { ":${_}:spotlessCheck"; ":${_}:detekt" } }
    'ReaderQuality' { ':feature:reader:spotlessCheck'; ':feature:reader:detekt'; '--continue' }
    'Device' {
        ':feature:reader:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.feature.reader.MediaLyricsTest'
    }
    'ReaderDevice' {
        ':feature:reader:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.feature.reader.ReaderChapterSourcePositionTest,io.shenread.feature.reader.ReaderPdfSearchTest,io.shenread.feature.reader.ReaderPositionTest,io.shenread.feature.reader.ReaderSearchTest,io.shenread.feature.reader.MediaLyricsTest'
    }
    'ComicDevice' {
        ':app:connectedDebugAndroidTest'
        '-Pandroid.testInstrumentationRunnerArguments.class=io.shenread.app.ComicWebtoonVisualAcceptanceTest'
    }
})
if ($Stage -in @('Format', 'Quality')) {
    $files = @(
        'core/model/src/main/kotlin/io/shenread/core/model/book/LrcLyrics.kt'
        'core/model/src/main/kotlin/io/shenread/core/model/book/PlaybackSession.kt'
        'core/model/src/test/kotlin/io/shenread/core/model/book/LrcLyricsTest.kt'
        'core/data/src/main/kotlin/io/shenread/core/data/repository/MediaLyricsRepository.kt'
        'core/datastore/src/main/kotlin/io/shenread/core/datastore/LyricOffsetStore.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/MediaLyrics.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/media/MediaLyricsViewModel.kt'
        'feature/reader/src/test/kotlin/io/shenread/feature/reader/media/MediaLyricsViewModelTest.kt'
        'feature/reader/src/test/kotlin/io/shenread/feature/reader/ReaderComicControllerTest.kt'
        'feature/reader/src/androidTest/kotlin/io/shenread/feature/reader/MediaLyricsTest.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/BodyReaderContent.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/FixedBookReader.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/ComicTextOverlay.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/OnlineComicPageReader.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/ReaderAppearanceQuickControls.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/ReaderComicController.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/ReaderViewModel.kt'
        'feature/reader/src/main/kotlin/io/shenread/feature/reader/media/BookMediaService.kt'
        'feature/reader/src/androidTest/kotlin/io/shenread/feature/reader/ReaderChapterSourcePositionTest.kt'
        'feature/reader/src/androidTest/kotlin/io/shenread/feature/reader/ReaderPdfSearchTest.kt'
        'feature/reader/src/androidTest/kotlin/io/shenread/feature/reader/ReaderPositionTest.kt'
        'feature/reader/src/androidTest/kotlin/io/shenread/feature/reader/ReaderSearchTest.kt'
    )
    $env:LYRICS_CHECK_FILES = Join-Path $artifactDirectory 'files.json'
    ConvertTo-Json -InputObject @($files | ForEach-Object { [IO.Path]::GetFullPath($_) }) |
        Set-Content -LiteralPath $env:LYRICS_CHECK_FILES -Encoding utf8
    $init = Join-Path $artifactDirectory 'lyrics.init.gradle'
    @'
gradle.projectsEvaluated {
    def changed = new groovy.json.JsonSlurper().parse(new File(System.getenv('LYRICS_CHECK_FILES')))
    allprojects { p ->
        def spotless = p.extensions.findByName('spotless')
        if (spotless != null && p != p.rootProject) {
            def prefix = p.projectDir.canonicalPath.toLowerCase() + File.separator
            def own = changed.findAll { path -> new File(path).canonicalPath.toLowerCase().startsWith(prefix) }
            spotless.kotlin { target(own.collect { path -> new File(path) }) }
            spotless.kotlinGradle { target([]) }
            p.tasks.matching { task -> task.name == 'detekt' }.configureEach {
                setSource(own.collect { path -> new File(path) })
            }
        }
    }
}
'@ | Set-Content -LiteralPath $init -Encoding utf8
    $targets += @('--init-script', $init, '--no-build-cache')
    if ($Stage -eq 'Quality') { $targets += '--continue' }
}
$log = Join-Path $artifactDirectory "$Stage.log"
& ./gradlew.bat @targets --console=plain --no-configuration-cache '-Pksp.incremental=false' *> $log
$status = $LASTEXITCODE
if ($Stage -in @('Device', 'ReaderDevice') -and $status -eq 0) {
    $captures = Join-Path $artifactDirectory 'captures'
    New-Item -ItemType Directory -Path $captures -Force | Out-Null
    foreach ($name in @('lyrics-light.png', 'lyrics-dark.png')) {
        & (Resolve-TestingAdb) -s $Device pull "/data/local/tmp/shenread-$name" (Join-Path $captures $name) *>> (Join-Path $artifactDirectory 'captures.log')
        if ($LASTEXITCODE -ne 0) { $status = $LASTEXITCODE }
    }
}
foreach ($module in @('core/model', 'feature/reader')) {
    if ($Stage -eq 'ReaderUnit' -and $module -ne 'feature/reader') { continue }
    $relative = if ($Stage -in @('Device', 'ReaderDevice')) { 'build/outputs/androidTest-results/connected/debug' }
        elseif ($module -eq 'core/model') { 'build/test-results/test' } else { 'build/test-results/testDebugUnitTest' }
    $report = Join-Path $module $relative
    if (($Stage -in @('Unit', 'ReaderUnit', 'Device', 'ReaderDevice')) -and (Test-Path -LiteralPath $report)) {
        $target = Join-Path $artifactDirectory ('reports/' + $module.Replace('/', '-'))
        New-Item -ItemType Directory -Path $target -Force | Out-Null
        Copy-Item -LiteralPath $report -Destination $target -Recurse -Force
    }
}
if ($Stage -eq 'ComicDevice') {
    $reports = 'app/build/outputs/androidTest-results/connected/debug'
    if (Test-Path -LiteralPath $reports) {
        Copy-Item -LiteralPath $reports -Destination (Join-Path $artifactDirectory 'comic-device-reports') -Recurse -Force
    }
}
[ordered]@{
    source = (Get-Location).Path
    revision = (& git rev-parse HEAD).Trim()
    command = './gradlew.bat ' + ($targets -join ' ')
    exitStatus = $status
    retention = 'Preserve reader and lyric validation reports and screenshots, including failures'
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $artifactDirectory 'check.json') -Encoding utf8
if ($status -ne 0) { Get-Content -LiteralPath $log -Tail 80 }
else { Get-Content -LiteralPath $log | Where-Object { $_ -match 'BUILD SUCCESSFUL|tests completed' } }
Write-Output "Log: $log"
exit $status
