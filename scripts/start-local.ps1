param([switch]$Build, [switch]$OfflineAi)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
. "$PSScriptRoot/runtime-env.ps1"
if ($OfflineAi) { $env:DEEPSEEK_API_KEY = '' }
Push-Location $projectRoot
try {
    if ($Build) {
        & "$PSScriptRoot/stop-local.ps1"
        & ./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" clean verify
        if ($LASTEXITCODE -ne 0) { throw 'Backend build failed' }
        & npm.cmd --prefix web ci
        if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
        & npm.cmd --prefix web run build
        if ($LASTEXITCODE -ne 0) { throw 'Web build failed' }
    }
    if (-not (Test-Path web/dist/index.html)) { throw 'Run npm.cmd --prefix web run build first.' }
    New-Item -ItemType Directory -Force .local/run | Out-Null
    $statePath = Join-Path $projectRoot '.local/run/services.json'
    $processes = @()
    if (Test-Path $statePath) { $processes = @(Get-Content $statePath -Raw | ConvertFrom-Json) }
    foreach ($service in @(@{Name='identity';Port=18081;Api='auth'},@{Name='trade';Port=18082;Api='trade'},@{Name='ai';Port=18083;Api='ai'})) {
        $name = $service.Name
        $jar = Join-Path $projectRoot "services/$name/target/$name-0.1.0-SNAPSHOT.jar"
        if (-not (Test-Path -LiteralPath $jar)) { throw "Missing $jar; build the reactor first." }
        $existing = $processes | Where-Object { $_.Service -eq $name }
        if ($existing) {
            $running = Get-Process -Id $existing.ProcessId -ErrorAction SilentlyContinue
            if ($running -and $running.StartTime.ToUniversalTime().Ticks -eq $existing.StartTimeUtcTicks) { Write-Host "$name already running (PID $($running.Id))."; continue }
            $processes = @($processes | Where-Object { $_.Service -ne $name })
        }
        if (Get-NetTCPConnection -LocalPort $service.Port -State Listen -ErrorAction SilentlyContinue) { throw "Port $($service.Port) is used by another process." }
        $process = Start-Process -FilePath (Join-Path $env:JAVA_HOME 'bin/java.exe') -ArgumentList @('-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-jar',('"' + $jar + '"')) -WorkingDirectory $projectRoot -WindowStyle Hidden -RedirectStandardOutput ".local/run/$name.log" -RedirectStandardError ".local/run/$name.err.log" -PassThru
        $processes += [pscustomobject]@{Service=$name; ProcessId=$process.Id; StartTimeUtcTicks=$process.StartTime.ToUniversalTime().Ticks}
        $processes | ConvertTo-Json -AsArray | Set-Content -LiteralPath $statePath -Encoding utf8
        $ready = $false
        for ($attempt=0; $attempt -lt 60; $attempt++) {
            try { $health=Invoke-RestMethod "http://127.0.0.1:$($service.Port)/api/$($service.Api)/health" -TimeoutSec 2; if ($health.status -eq 'UP') { $ready=$true; break } } catch {}
            if ($process.HasExited) { throw "$name exited. See .local/run/$name.err.log" }
            Start-Sleep -Milliseconds 500
        }
        if (-not $ready) { throw "$name readiness timeout. See .local/run/$name.log" }
        Write-Host "$name UP (PID $($process.Id))."
    }
    $containerName = 'idle-market-local-web'
    $owned = & docker container inspect --format '{{index .Config.Labels "idle.market.project"}}' $containerName 2>$null
    if ($LASTEXITCODE -eq 0) {
        if ($owned -ne $projectRoot) { throw "Container $containerName belongs to another workspace." }
        & docker rm -f $containerName | Out-Null
        if ($LASTEXITCODE -ne 0) { throw 'Could not replace project local Nginx.' }
    }
    $dockerArgs = @('run','-d','--name',$containerName,'--platform','linux/amd64','--label',"idle.market.project=$projectRoot",'-p','127.0.0.1:8080:80',
        '--mount',"type=bind,source=$projectRoot/web/dist,target=/usr/share/nginx/html,readonly",
        '--mount',"type=bind,source=$projectRoot/web/nginx.local.conf,target=/etc/nginx/conf.d/default.conf,readonly",
        '--mount',"type=bind,source=$projectRoot/web/proxy_params,target=/etc/nginx/proxy_params,readonly",
        'nginx:1.28.0-alpine@sha256:30f1c0d78e0ad60901648be663a710bdadf19e4c10ac6782c235200619158284')
    & docker @dockerArgs
    if ($LASTEXITCODE -ne 0) { throw 'Nginx start failed.' }
    $entryReady = $false
    for ($attempt=0; $attempt -lt 40; $attempt++) {
        try {
            $healthy = 0
            foreach ($apiName in @('auth','trade','ai')) {
                if ((Invoke-RestMethod "http://127.0.0.1:8080/api/$apiName/health" -TimeoutSec 2).status -eq 'UP') { $healthy++ }
            }
            if ($healthy -eq 3) { $entryReady = $true; break }
        } catch {}
        Start-Sleep -Milliseconds 250
    }
    if (-not $entryReady) { throw 'Nginx entry readiness failed. Inspect docker logs idle-market-local-web.' }
    Write-Host 'Local entry: http://127.0.0.1:8080 (Java on host; root Compose contains db only).'
} finally { Pop-Location }

