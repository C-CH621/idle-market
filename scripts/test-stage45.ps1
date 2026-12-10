param([switch]$WithDatabase)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
Push-Location $projectRoot
try {
    # Test properties and loopback doubles override the model; no real provider request is made.
    & ./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" test
    if ($LASTEXITCODE -ne 0) { throw 'Backend tests failed; inspect services/*/target/surefire-reports.' }
    & npm.cmd --prefix web test
    if ($LASTEXITCODE -ne 0) { throw 'Frontend unit tests failed.' }
    & npm.cmd --prefix web run build
    if ($LASTEXITCODE -ne 0) { throw 'Frontend production build failed.' }
    & node scripts/browser-stage45.mjs
    if ($LASTEXITCODE -ne 0) { throw 'Fixed-double browser checks failed.' }
    & ./scripts/check-source.ps1
    if ($WithDatabase) { & ./scripts/test-db.ps1 }
    Write-Host 'PASS stage 4-5 fixed-model automated acceptance.'
} finally { Pop-Location }
