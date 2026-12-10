param([string]$BaseUrl='http://127.0.0.1:8080', [switch]$FreshProject)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/compose-env.ps1"
Push-Location $projectRoot
try {
    # The complete rebuild/start commands are documented in docs/manual-stage67.md.
    & "$PSScriptRoot/smoke.ps1" -BaseUrl $BaseUrl -Mode Template -WithCompose
    $prevEap = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try {
        & ./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" -pl services/ai -am '-Dtest=AiApiTest#firstModelTimeoutFallsBackToOriginalStatistics,DeepSeekTimeoutTest' '-Dsurefire.failIfNoSpecifiedTests=false' test *> docs/evidence/local/stage7-timeout-recheck.log
    } finally { $ErrorActionPreference = $prevEap }
    if ($LASTEXITCODE -ne 0) { throw 'Model timeout injection failed; see stage7-timeout-recheck.log' }
    $line=Get-Content -LiteralPath docs/evidence/local/stage7-timeout-recheck.log | Where-Object { $_ -match '^TIMEOUT_EVIDENCE ' } | Select-Object -Last 1
    if (-not $line) { throw 'Timeout test did not emit evidence' }
    $timeout=$line.Substring(17) | ConvertFrom-Json
    $timeout | ConvertTo-Json | Set-Content -LiteralPath docs/evidence/local/stage7-model-timeout.json -Encoding utf8
    Get-Content -LiteralPath docs/evidence/local/stage7-timeout-recheck.log | Where-Object { $_.Contains($timeout.requestId) } | Set-Content -LiteralPath docs/evidence/local/stage7-timeout-request-trace.log -Encoding utf8
    & "$PSScriptRoot/verify-compose.ps1" -FreshProject:$FreshProject
    & "$PSScriptRoot/check-source.ps1"
    Write-Host 'PASS stage 6/7 container regression and fixed HTTP model timeout injection.'
} finally { Pop-Location }
