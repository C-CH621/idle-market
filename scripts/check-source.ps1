# Source hygiene checks only. These do not stage, commit or package anything.
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
Push-Location $projectRoot
try {
    $forbidden = @('.env','.env.local','.local/tmp/probe','stage/probe','dist/probe','verify/probe','docs/evidence/local/probe.png')
    $forbidden += @(Get-ChildItem -LiteralPath $projectRoot -Filter '*.pdf' -File | ForEach-Object Name)
    $hasGit = [bool](Get-Command git -ErrorAction SilentlyContinue)
    $isGitRepo = Test-Path -LiteralPath (Join-Path $projectRoot '.git')
    $hasRg = [bool](Get-Command rg -ErrorAction SilentlyContinue)
    if ($hasGit -and $isGitRepo) {
        foreach ($path in $forbidden) {
            & git check-ignore --quiet -- $path
            if ($LASTEXITCODE -ne 0) { throw "Sensitive or generated path is not ignored: $path" }
        }
        & git check-ignore --quiet -- .env.example
        if ($LASTEXITCODE -eq 0) { throw '.env.example must remain versioned source' }
    } else {
        $ignoreLines = @(Get-Content -LiteralPath .gitignore | ForEach-Object { $_.Trim() })
        foreach ($rule in @('.env','.env.*','!.env.example','.local/','stage/','dist/','verify/','docs/evidence/local/','/*.pdf')) {
            if ($rule -notin $ignoreLines) { throw "Missing .gitignore rule: $rule" }
        }
    }
    if ($hasRg) {
        $files = @(& rg --files --hidden --no-ignore-parent -g '!.git/**' -g '!.local/**' -g '!web/node_modules/**' -g '!**/target/**' -g '!web/dist/**' -g '!docs/evidence/local/**' -g '!stage/**' -g '!dist/**' -g '!verify/**')
        if ($LASTEXITCODE -ne 0) { throw 'rg source enumeration failed' }
    } else {
        $rootPrefix = $projectRoot.TrimEnd('\','/') + '\'
        $files = @(Get-ChildItem -LiteralPath $projectRoot -Recurse -File -Force | ForEach-Object {
            $rel = $_.FullName.Substring($rootPrefix.Length).Replace('\','/')
            if ($rel -notmatch '(^|/)(\.git|\.local|node_modules|target)/|^web/dist/|^docs/evidence/local/|^(stage|dist|verify)/') { $rel }
        })
    }
    $shellFiles=@($files | Where-Object { $_ -like '*.sh' -or $_ -eq 'mvnw' })
    foreach ($path in $shellFiles) {
        $bytes=[IO.File]::ReadAllBytes((Join-Path $projectRoot $path))
        if ($bytes -contains 13) { throw "CRLF found in $path" }
        if ($bytes.Length -ge 3 -and $bytes[0] -eq 239 -and $bytes[1] -eq 187 -and $bytes[2] -eq 191) { throw "UTF-8 BOM found in $path" }
    }
    foreach ($required in @('.env','.local','stage','dist','verify','docs/evidence/local','/*.pdf')) {
        if ($required -notin @(Get-Content -LiteralPath .dockerignore)) { throw "Missing Docker context exclusion: $required" }
    }
    if ($hasGit -and $isGitRepo) {
        $tracked=@(& git ls-files)
        foreach ($path in $tracked) {
            if ($path -match '(^|/)(\.local|stage|dist|verify|node_modules|target)/|^docs/evidence/local/|^\.env($|\.)' -and $path -ne '.env.example') { throw "Forbidden tracked file: $path" }
            if ($path -match '^[^/]+\.pdf$') { throw "Root PDF is tracked: $path" }
        }
    } elseif ($isGitRepo -and (Test-Path -LiteralPath (Join-Path $projectRoot '.git/index'))) {
        throw 'git is unavailable on PATH while .git/index exists; run with git installed to verify tracked files'
    }
    & node scripts/generate-catalog-sql.mjs --check
    if ($LASTEXITCODE -ne 0) { throw 'Dictionary and migration are inconsistent' }
    & node scripts/generate-mock-prices.mjs --check
    if ($LASTEXITCODE -ne 0) { throw 'Mock prices CSV is inconsistent with generator' }
    Write-Host "PASS source exclusions, LF/BOM ($($shellFiles.Count) scripts), catalog SQL, and mock prices consistency."
} finally { Pop-Location }
