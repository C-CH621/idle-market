param([switch]$VerifyOnly)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
. "$PSScriptRoot/runtime-env.ps1"
Push-Location $projectRoot
try {
    foreach ($line in Get-Content -LiteralPath .env) {
        if ($line -match '^(IDENTITY_DB_PASSWORD|TRADE_DB_PASSWORD|DB_PORT)=(.*)$') {
            [Environment]::SetEnvironmentVariable($Matches[1], $Matches[2], 'Process')
        }
    }
    $env:DB_JDBC_BASE = "jdbc:opengauss://127.0.0.1:$env:DB_PORT/postgres"
    $env:DB_VERIFY_ONLY = $(if ($VerifyOnly) { '1' } else { '0' })
    & ./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" -Pdb-it verify
    if ($LASTEXITCODE -ne 0) { throw 'Real JDBC integration tests failed. See services/*/target/failsafe-reports.' }
} finally {
    Remove-Item Env:IDENTITY_DB_PASSWORD,Env:TRADE_DB_PASSWORD,Env:DB_VERIFY_ONLY,Env:DB_JDBC_BASE -ErrorAction SilentlyContinue
    Pop-Location
}
