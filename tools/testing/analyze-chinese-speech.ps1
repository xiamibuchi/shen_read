param([Parameter(Mandatory)][string]$AudioDirectory)
$ErrorActionPreference = 'Stop'
if (-not $env:DEV_ARTIFACT_DIR) { throw 'Run through the dev-storage wrapper, using Windows PowerShell for System.Speech.' }
Add-Type -AssemblyName System.Speech
$recognizerInfo = [System.Speech.Recognition.SpeechRecognitionEngine]::InstalledRecognizers() |
    Where-Object { $_.Culture.Name -eq 'zh-CN' } | Select-Object -First 1
if (-not $recognizerInfo) { throw 'No installed zh-CN Windows dictation recognizer.' }
$inputRoot = [IO.Path]::GetFullPath($AudioDirectory)
$report = Get-Content -LiteralPath (Join-Path $inputRoot 'report.json') -Raw -Encoding UTF8 | ConvertFrom-Json

function Normalize-Transcript([string]$Text) {
    return [regex]::Replace($Text.ToLowerInvariant(), '[^\p{L}\p{N}]', '')
}
function Measure-CharacterError([string]$Expected, [string]$Actual) {
    $left = Normalize-Transcript $Expected
    $right = Normalize-Transcript $Actual
    $previous = New-Object int[] ($right.Length + 1)
    for ($column = 0; $column -le $right.Length; $column++) { $previous[$column] = $column }
    for ($row = 1; $row -le $left.Length; $row++) {
        $current = New-Object int[] ($right.Length + 1)
        $current[0] = $row
        for ($column = 1; $column -le $right.Length; $column++) {
            $cost = if ($left[$row - 1] -eq $right[$column - 1]) { 0 } else { 1 }
            $current[$column] = [Math]::Min([Math]::Min($current[$column - 1] + 1, $previous[$column] + 1), $previous[$column - 1] + $cost)
        }
        $previous = $current
    }
    return $previous[$right.Length] / [Math]::Max(1, $left.Length)
}
$results = foreach ($sample in $report.samples) {
    $recognizer = New-Object System.Speech.Recognition.SpeechRecognitionEngine($recognizerInfo)
    try {
        $recognizer.LoadGrammar((New-Object System.Speech.Recognition.DictationGrammar))
        $recognizer.SetInputToWaveFile((Join-Path $inputRoot ($sample.name + '.wav')))
        $segments = New-Object 'System.Collections.Generic.List[object]'
        while ($true) {
            try {
                $phrase = $recognizer.Recognize([TimeSpan]::FromSeconds(30))
            } catch {
                # SAPI releases an exhausted WAV input before the next synchronous call.
                if ($segments.Count -gt 0 -and $_.Exception.InnerException -is [InvalidOperationException] -and
                    $_.Exception.InnerException.Message -match 'No audio input') { break }
                throw
            }
            if ($null -eq $phrase) { break }
            $segments.Add([ordered]@{text = $phrase.Text; confidence = $phrase.Confidence})
        }
        $transcript = ($segments | ForEach-Object { $_.text }) -join ''
        [ordered]@{
            name = $sample.name; reference = $sample.text; transcript = $transcript
            characterErrorRate = Measure-CharacterError $sample.text $transcript
            segments = @($segments.ToArray()); audio = Join-Path $inputRoot ($sample.name + '.wav')
        }
    } finally { $recognizer.Dispose() }
}
$output = Join-Path $env:DEV_ARTIFACT_DIR 'chinese-speech-asr.json'
[ordered]@{
    source = $inputRoot; recognizer = $recognizerInfo.Name; grammar = 'Open dictation; no reference-text grammar'
    samples = @($results); exitCode = 0
    limitation = 'ASR error includes recognizer errors; it is not a human naturalness or pronunciation score.'
    retention = 'Keep transcripts alongside original WAVs for review.'
} | ConvertTo-Json -Depth 7 | Set-Content -LiteralPath $output -Encoding UTF8
$results | ForEach-Object { Write-Output ("{0}: CER {1:P1}; {2}" -f $_.name, $_.characterErrorRate, $_.transcript) }
Write-Output "Report: $output"
