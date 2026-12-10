param([ValidateSet('all','identity','trade','ai')][string]$Service = 'all')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
$statePath = Join-Path $projectRoot '.local/run/services.json'
if (Test-Path -LiteralPath $statePath) {
    $remaining = @()
    foreach ($saved in @(Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json)) {
        if ($Service -ne 'all' -and $saved.Service -ne $Service) { $remaining += $saved; continue }
        $running = Get-Process -Id $saved.ProcessId -ErrorAction SilentlyContinue
        if ($running -and $running.StartTime.ToUniversalTime().Ticks -eq $saved.StartTimeUtcTicks) {
            $command = (Get-CimInstance Win32_Process -Filter "ProcessId = $($saved.ProcessId)").CommandLine
            $expected = Join-Path $projectRoot "services/$($saved.Service)/target/$($saved.Service)-0.1.0-SNAPSHOT.jar"
            if (-not $command -or -not $command.Contains($expected)) { throw "PID $($saved.ProcessId) no longer matches this checkout." }
            Stop-Process -Id $saved.ProcessId
            Wait-Process -Id $saved.ProcessId -Timeout 15 -ErrorAction SilentlyContinue
            Write-Host "Stopped $($saved.Service)."
        }
    }
    if ($remaining.Count -gt 0) { $remaining | ConvertTo-Json -AsArray | Set-Content -LiteralPath $statePath -Encoding utf8 }
    else { Remove-Item -LiteralPath $statePath }
}
if ($Service -ne 'all') { Write-Host "Stopped selected local service: $Service. Other services and database are retained."; return }
$owned = & docker container inspect --format '{{index .Config.Labels "idle.market.project"}}' idle-market-local-web 2>$null
if ($LASTEXITCODE -eq 0 -and $owned -eq $projectRoot) {
    & docker rm -f idle-market-local-web
    if ($LASTEXITCODE -ne 0) { throw 'Could not stop local Nginx.' }
}
Write-Host 'Database and its named volume are retained.'
