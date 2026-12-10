param([switch]$DisableModelKey)
# Local runtime credentials only; never write them to source or echo their values.
. "$PSScriptRoot/env.ps1"
if (-not (Test-Path -LiteralPath (Join-Path $projectRoot '.env'))) { throw 'Create .env from .env.example and configure local database passwords first.' }
foreach ($line in Get-Content -LiteralPath (Join-Path $projectRoot '.env')) {
    if ($line -match '^(IDENTITY_DB_PASSWORD|TRADE_DB_PASSWORD|DB_PORT|JWT_SECRET|JWT_TTL_SECONDS|INTERNAL_API_TOKEN|DEEPSEEK_API_KEY|DEEPSEEK_MODEL|DEEPSEEK_TIMEOUT_MS)=(.*)$') {
        $settingName = $Matches[1]; $settingValue = $Matches[2].Trim()
        if ($settingName -eq 'DEEPSEEK_API_KEY' -and ($DisableModelKey -or -not $settingValue -or $settingValue.StartsWith('REPLACE_'))) {
            # On Windows, setting an env var to '' deletes it, causing docker compose to fall back to .env.
            # A single space stays set in the process environment, overrides .env, and satisfies key.isBlank() in DeepSeekClient.
            [Environment]::SetEnvironmentVariable($settingName, ' ', 'Process'); continue
        }
        if ($settingValue -and -not $settingValue.StartsWith('REPLACE_')) { [Environment]::SetEnvironmentVariable($settingName, $settingValue, 'Process') }
    }
}
if ($DisableModelKey) { $env:DEEPSEEK_API_KEY = ' ' }
if (-not $env:DB_PORT) { $env:DB_PORT = '15432' }
$env:DB_JDBC_BASE = "jdbc:opengauss://127.0.0.1:$env:DB_PORT/postgres"
if (-not $env:JWT_SECRET) {
    $secretPath = Join-Path $projectRoot '.local/run/jwt.secret'
    New-Item -ItemType Directory -Force -Path (Split-Path $secretPath -Parent) | Out-Null
    if (-not (Test-Path -LiteralPath $secretPath)) {
        $secretBytes = [Security.Cryptography.RandomNumberGenerator]::GetBytes(48)
        [IO.File]::WriteAllText($secretPath, [Convert]::ToBase64String($secretBytes))
    }
    $env:JWT_SECRET = [IO.File]::ReadAllText($secretPath).Trim()
}
if ([Text.Encoding]::UTF8.GetByteCount($env:JWT_SECRET) -lt 32) { throw 'JWT_SECRET must contain at least 32 bytes.' }
if (-not $env:INTERNAL_API_TOKEN) {
    $internalSecretPath = Join-Path $projectRoot '.local/run/internal.secret'
    New-Item -ItemType Directory -Force -Path (Split-Path $internalSecretPath -Parent) | Out-Null
    if (-not (Test-Path -LiteralPath $internalSecretPath)) {
        [IO.File]::WriteAllText($internalSecretPath, [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48)))
    }
    $env:INTERNAL_API_TOKEN = [IO.File]::ReadAllText($internalSecretPath).Trim()
}
if ($env:INTERNAL_API_TOKEN.Length -lt 32) { throw 'INTERNAL_API_TOKEN must contain at least 32 characters.' }
