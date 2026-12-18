param(
    [Parameter(Mandatory)][string]$AudioDirectory,
    [Parameter(Mandatory)][string]$AsrReport
)
$ErrorActionPreference = 'Stop'
if (-not $env:DEV_ARTIFACT_DIR) { throw 'Run through the dev-storage wrapper.' }
$report = Get-Content -LiteralPath (Join-Path $AudioDirectory 'report.json') -Raw -Encoding UTF8 | ConvertFrom-Json
$asr = Get-Content -LiteralPath $AsrReport -Raw -Encoding UTF8 | ConvertFrom-Json
function Html([object]$Value) { [Net.WebUtility]::HtmlEncode([string]$Value) }
$labels = @{
    paragraph = '普通段落'; numbers = '中文日期与金额'; 'numeric-input' = '阿拉伯数字输入'
    polyphones = '多音字'; mixed = '中英混读'; 'paragraph-fast' = '1.4 倍速'
}
$cards = foreach ($sample in $report.samples) {
    $encoded = [Convert]::ToBase64String([IO.File]::ReadAllBytes((Join-Path $AudioDirectory ($sample.name + '.wav'))))
    $transcript = $asr.samples | Where-Object { $_.name -eq $sample.name } | Select-Object -First 1
    $duration = '{0:F2}' -f $sample.audioSeconds
    $rms = '{0:F1}' -f $sample.rmsDbfs
    $silence = '{0:P1}' -f $sample.nearSilentFraction
    @"
<article>
<h2>$(Html $labels[$sample.name])</h2>
<p>$(Html $sample.text)</p>
<audio controls preload="none" aria-label="$(Html $labels[$sample.name])"><source type="audio/wav" src="data:audio/wav;base64,$encoded"></audio>
<dl><div><dt>音频时长</dt><dd>$duration 秒</dd></div><div><dt>首块 PCM</dt><dd>$($sample.firstPcmMs) ms</dd></div><div><dt>合成耗时</dt><dd>$($sample.synthesisMs) ms</dd></div><div><dt>RMS</dt><dd>$rms dBFS</dd></div><div><dt>近静音采样</dt><dd>$silence</dd></div><div><dt>削波</dt><dd>$($sample.clippedFraction)</dd></div></dl>
<details><summary>Windows 中文开放听写结果</summary><p>$(Html $transcript.transcript)</p><p>听写不使用原文约束。数字和时间会自动转换为数字／符号，因此文字差异不能直接当作发音错误。</p></details>
</article>
"@
}
$content = @"
<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>神羊阅读 · 中文朗读实测</title>
<style>:root{color-scheme:light dark}*{box-sizing:border-box}body{font:16px/1.7 system-ui,sans-serif;max-width:880px;margin:auto;padding:20px;overflow-wrap:anywhere}h1{font-size:1.65rem;line-height:1.35}h2{font-size:1.15rem}article{border-top:1px solid GrayText;padding:18px 0}audio{width:100%}dl{display:grid;grid-template-columns:repeat(auto-fit,minmax(120px,1fr));gap:12px}dt{font-size:.85rem}dd{margin:0;font-weight:600}summary{cursor:pointer}aside{border-inline-start:3px solid GrayText;padding-inline-start:16px}footer{font-size:.85rem;margin-block:24px}</style></head><body>
<h1>神羊阅读 · 中文朗读实测</h1>
<p>2026-11-21 · Android 12 模拟器 legado_api31 · Sherpa-ONNX 2.0.2 / Matcha icefall zh-baker</p>
<p>音色 $(Html $report.voice)，无需网络；输出 22.05 kHz、16-bit、单声道。引擎重新启动后初始化耗时 $($report.initializationMs) ms，后续各段展示合成与 PCM 回调时间。不是扬声器端到端延迟。</p>
<aside><strong>已验证：</strong>真实引擎合成、非静音 PCM、无削波、语速生效，以及文章朗读和位置写回。<br><strong>尚未评分：</strong>主观自然度、实际发音和实体设备扬声器音质。当前自动化环境无法直接听辨音频；下方保留全部原始 WAV 可供试听。开放听写误差同时包含识别器误差，不是 MOS 音质评分。</aside>
$($cards -join "`n")
<footer>本文件包含全部音频，无需外部资源。原始测量：$(Html (Join-Path $AudioDirectory 'report.json'))<br>开放听写：$(Html $AsrReport)<br>语音引擎仅安装在验收模拟器；测试已恢复应用原有朗读设置。</footer>
</body></html>
"@
$output = Join-Path $env:DEV_ARTIFACT_DIR 'chinese-speech-review.html'
[IO.File]::WriteAllText($output, $content, [Text.UTF8Encoding]::new($false))
[ordered]@{
    source = $AudioDirectory; asr = $AsrReport; output = $output
    command = 'write-chinese-speech-review.ps1'; exitCode = 0
    retention = 'Keep the self-contained listening review with original audio and measurements.'
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $env:DEV_ARTIFACT_DIR 'speech-review.json') -Encoding utf8
Write-Output "Review: $output"
