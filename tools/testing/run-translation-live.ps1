param(
    [string]$BaseUrl = 'http://127.0.0.1:11434/v1',
    [string]$Model = 'qwen2.5:14b',
    [string]$ApiKey = 'ollama-local'
)

$ErrorActionPreference = 'Stop'
$env:SHENREAD_TRANSLATION_LIVE_BASE_URL = $BaseUrl
$env:SHENREAD_TRANSLATION_LIVE_MODEL = $Model
$env:SHENREAD_TRANSLATION_LIVE_KEY = $ApiKey

& pwsh -NoProfile -File "$HOME/.config/dev-storage/run.ps1" `
    translation-live-ollama `
    ./gradlew.bat `
    :core:data:testDebugUnitTest `
    --tests 'io.shenread.core.data.translation.OpenAiCompatibleTextTranslationProviderLiveTest' `
    --no-daemon
exit $LASTEXITCODE
