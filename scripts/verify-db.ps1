# Two init runs, real JDBC tests, restart, then a read-only probe check without reseeding.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
Push-Location $projectRoot
try {
    & docker compose up -d db
    if ($LASTEXITCODE -ne 0) { throw 'Could not start database' }
    function Counts {
        $output = & docker compose exec -T db bash -c 'su - omm -c "gsql -X -d postgres -p 5432 -tA -v ON_ERROR_STOP=1 -f /project-db/counts.sql"'
        if ($LASTEXITCODE -ne 0) { throw 'Database counts query failed' }
        return @($output | Where-Object { $_ -match '^[a-z_]+=' })
    }
    & docker compose exec -T db bash /project-db/init.sh
    if ($LASTEXITCODE -ne 0) { throw 'First initialization failed' }
    $first=Counts
    & docker compose exec -T db bash /project-db/init.sh
    if ($LASTEXITCODE -ne 0) { throw 'Repeated initialization failed' }
    $second=Counts
    if (($first -join "`n") -ne ($second -join "`n")) { throw 'Counts or existing probe records changed after repeated init' }
    Write-Host 'PASS two initializations have identical migration, dictionary and probe counts.'
    & "$PSScriptRoot/test-db.ps1"
    $before=Counts
    $started=Get-Date
    & docker compose restart db
    if ($LASTEXITCODE -ne 0) { throw 'Database restart failed' }
    $ready=$false
    for ($attempt=0; $attempt -lt 90; $attempt++) {
        $health=& docker inspect --format '{{.State.Health.Status}}' ((& docker compose ps -q db))
        if ($LASTEXITCODE -eq 0 -and $health -eq 'healthy') { $ready=$true; break }
        Start-Sleep -Seconds 1
    }
    if (-not $ready) { throw 'Database did not become healthy after restart' }
    $recoverySeconds=[Math]::Round(((Get-Date)-$started).TotalSeconds,2)
    # Compare BEFORE any JDBC verifier is allowed to run again.
    $after=Counts
    if (($before -join "`n") -ne ($after -join "`n")) { throw 'Persistent records or dictionary changed across db restart' }
    & "$PSScriptRoot/test-db.ps1" -VerifyOnly
    [pscustomobject]@{passed=$true;initRuns=2;restartRecoverySeconds=$recoverySeconds;before=$before;after=$after;verifiedWithoutReseeding=$true} |
        ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $projectRoot 'docs/evidence/local/db-stage12.json') -Encoding utf8
    Write-Host "PASS restart persistence, recovery ${recoverySeconds}s; JDBC recheck passed without reseeding."
} finally { Pop-Location }
