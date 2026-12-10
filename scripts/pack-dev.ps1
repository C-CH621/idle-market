# Package clean developer source archive (without Docker images) and run independent unpack verification.
$ErrorActionPreference = 'Stop'
try {
    $utf8NoBom = [Text.UTF8Encoding]::new($false)
    [Console]::InputEncoding = $utf8NoBom
    [Console]::OutputEncoding = $utf8NoBom
    $OutputEncoding = $utf8NoBom
} catch {}

. "$PSScriptRoot/env.ps1"

$psExe = (Get-Process -Id $PID).Path
$tarCmd = Get-Command 'tar.exe' -ErrorAction SilentlyContinue
if (-not $tarCmd) { throw '未找到 Windows 自带 tar.exe，无法执行无损打包与解压验收。' }

$rootPrefix = $projectRoot.TrimEnd('\', '/') + '\'
$excludedDirNames = @('.git', '.local', 'target', 'node_modules', '.idea', '.vscode')
$excludedTopDirs = @('stage', 'dist', 'verify')
$excludedRelDirs = @('docs/evidence/local', 'web/dist')

function Test-ExcludedDirectory([string]$Name, [string]$RelPath) {
    $lowerName = $Name.ToLowerInvariant()
    $lowerRel = $RelPath.ToLowerInvariant()
    if ($excludedDirNames -contains $lowerName) { return $true }
    if ($lowerRel -notmatch '/' -and ($excludedTopDirs -contains $lowerName)) { return $true }
    if ($excludedRelDirs -contains $lowerRel) { return $true }
    return $false
}

function Test-ExcludedFile([string]$Name, [string]$RelPath) {
    $lowerName = $Name.ToLowerInvariant()
    $lowerRel = $RelPath.ToLowerInvariant()
    if (($lowerName -eq '.env' -or $lowerName.StartsWith('.env.')) -and $lowerName -ne '.env.example') { return $true }
    if ($lowerName -eq '.ds_store') { return $true }
    if ($lowerRel -match '^[^/]+\.pdf$') { return $true }
    if ($lowerName.EndsWith('.key') -or $lowerName.EndsWith('.pem') -or $lowerName.EndsWith('.log')) { return $true }
    return $false
}

function Copy-CleanTree([string]$SourceDir, [string]$TargetDir, [ref]$CopiedCount) {
    $entries = @(Get-ChildItem -LiteralPath $SourceDir -Force)
    foreach ($entry in $entries) {
        $relPath = $entry.FullName.Substring($rootPrefix.Length).Replace('\', '/')
        if ($entry.PSIsContainer) {
            if (Test-ExcludedDirectory -Name $entry.Name -RelPath $relPath) { continue }
            $nextTarget = Join-Path $TargetDir $entry.Name
            New-Item -ItemType Directory -Force -Path $nextTarget | Out-Null
            Copy-CleanTree -SourceDir $entry.FullName -TargetDir $nextTarget -CopiedCount $CopiedCount
        } else {
            if (Test-ExcludedFile -Name $entry.Name -RelPath $relPath) { continue }
            if (-not (Test-Path -LiteralPath $TargetDir)) {
                New-Item -ItemType Directory -Force -Path $TargetDir | Out-Null
            }
            $destFile = Join-Path $TargetDir $entry.Name
            [IO.File]::Copy($entry.FullName, $destFile, $true)
            $CopiedCount.Value++
        }
    }
}

# 1. Source hygiene check in workspace root
Write-Host '[1/5] 校验源工作区规范与一致性 (scripts/check-source.ps1)...'
Push-Location $projectRoot
try {
    & $psExe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $projectRoot 'scripts/check-source.ps1')
    if ($LASTEXITCODE -ne 0) { throw "源工作区 scripts/check-source.ps1 失败 (exit code $LASTEXITCODE)" }
} finally { Pop-Location }

# 2. Clean and rebuild stage/dev-source/idle-market-dev/
Write-Host '[2/5] 清理并组装干净源码至 stage/dev-source/idle-market-dev/...'
$stageParent = Join-Path $projectRoot 'stage/dev-source'
$stageAppDir = Join-Path $stageParent 'idle-market-dev'
if (Test-Path -LiteralPath $stageParent) {
    Remove-Item -LiteralPath $stageParent -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $stageAppDir | Out-Null

$stagedCount = 0
Copy-CleanTree -SourceDir $projectRoot -TargetDir $stageAppDir -CopiedCount ([ref]$stagedCount)
if ($stagedCount -le 0) { throw '暂存目录未复制到任何源码文件。' }
Write-Host "      已组装源码文件数: $stagedCount"

# 3. Archive with Windows built-in tar.exe
Write-Host '[3/5] 使用 tar.exe 打包至 dist/idle-market-dev-source.zip...'
$distDir = Join-Path $projectRoot 'dist'
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
$zipPath = Join-Path $distDir 'idle-market-dev-source.zip'
if (Test-Path -LiteralPath $zipPath) {
    Remove-Item -LiteralPath $zipPath -Force
}
& $tarCmd.Source -a -cf $zipPath -C $stageParent 'idle-market-dev'
if ($LASTEXITCODE -ne 0) { throw "tar.exe 打包失败 (exit code $LASTEXITCODE)" }
if (-not (Test-Path -LiteralPath $zipPath)) { throw "未找到打包产物: $zipPath" }

# 4. Unpack into isolated verify/dev-<shortGuid>/ and validate
$shortGuid = [guid]::NewGuid().ToString('N').Substring(0, 8)
$verifyRoot = Join-Path $projectRoot "verify/dev-$shortGuid"
$verifyAppDir = Join-Path $verifyRoot 'idle-market-dev'
Write-Host "[4/5] 独立解包至 $verifyRoot 并执行自动验收..."
New-Item -ItemType Directory -Force -Path $verifyRoot | Out-Null
& $tarCmd.Source -xf $zipPath -C $verifyRoot
if ($LASTEXITCODE -ne 0) { throw "tar.exe 解压失败 (exit code $LASTEXITCODE)" }

$topEntries = @(Get-ChildItem -LiteralPath $verifyRoot -Force)
if ($topEntries.Count -ne 1 -or -not $topEntries[0].PSIsContainer -or $topEntries[0].Name -ne 'idle-market-dev') {
    $names = ($topEntries | ForEach-Object Name) -join ', '
    throw "解压顶层目录结构异常，期望仅包含 idle-market-dev/，实际: $names"
}

# 4a. Assert all required key files exist
$requiredFiles = @(
    'HANDOVER.md',
    'AGENTS.md',
    'README.md',
    '.env.example',
    '.gitignore',
    '.gitattributes',
    '.dockerignore',
    'compose.yaml',
    'compose.build.yaml',
    'pom.xml',
    'mvnw',
    'mvnw.cmd',
    'db/init.sh',
    'data/catalog.json',
    'data/mock-prices.csv',
    'web/package.json',
    'web/package-lock.json',
    'scripts/check-source.ps1',
    'scripts/seed-market.ps1',
    'web/Dockerfile',
    'services/identity/Dockerfile',
    'services/trade/Dockerfile',
    'services/ai/Dockerfile'
)
$missingFiles = @()
foreach ($req in $requiredFiles) {
    if (-not (Test-Path -LiteralPath (Join-Path $verifyAppDir $req) -PathType Leaf)) {
        $missingFiles += $req
    }
}
if ($missingFiles.Count -gt 0) {
    throw "解压包缺少关键文件: $($missingFiles -join ', ')"
}
Write-Host "      [PASS] 关键文件齐全 ($($requiredFiles.Count)/$($requiredFiles.Count))"

# 4b. Assert zero sensitive or junk paths (must run before check-source.ps1 creates .local/ etc.)
$verifyPrefix = $verifyAppDir.TrimEnd('\', '/') + '\'
$allUnpackedItems = @(Get-ChildItem -LiteralPath $verifyAppDir -Recurse -Force)
$unpackedFiles = @($allUnpackedItems | Where-Object { -not $_.PSIsContainer })
if ($unpackedFiles.Count -ne $stagedCount) {
    throw "解压后文件总数 ($($unpackedFiles.Count)) 与暂存文件总数 ($stagedCount) 不一致"
}

$forbiddenHits = [Collections.Generic.List[string]]::new()
foreach ($item in $allUnpackedItems) {
    $rel = $item.FullName.Substring($verifyPrefix.Length).Replace('\', '/')
    $lowerRel = $rel.ToLowerInvariant()
    $lowerName = $item.Name.ToLowerInvariant()
    $isForbidden = $false
    if ($lowerRel -match '(^|/)(\.git|\.local|target|node_modules|\.idea|\.vscode)(/|$)') { $isForbidden = $true }
    elseif ($lowerRel -match '^(stage|dist|verify)(/|$)') { $isForbidden = $true }
    elseif ($lowerRel -match '^docs/evidence/local(/|$)') { $isForbidden = $true }
    elseif ($lowerRel -match '^web/dist(/|$)') { $isForbidden = $true }
    elseif (-not $item.PSIsContainer) {
        if (($lowerName -eq '.env' -or $lowerName.StartsWith('.env.')) -and $lowerName -ne '.env.example') { $isForbidden = $true }
        elseif ($lowerName -eq '.ds_store') { $isForbidden = $true }
        elseif ($lowerName.EndsWith('.pdf') -or $lowerName.EndsWith('.key') -or $lowerName.EndsWith('.pem') -or $lowerName.EndsWith('.log')) { $isForbidden = $true }
    }
    if ($isForbidden) { $forbiddenHits.Add($rel) }
}
if ($forbiddenHits.Count -gt 0) {
    throw "解压包检测到敏感或垃圾路径 ($($forbiddenHits.Count) 项): $($forbiddenHits -join ', ')"
}
Write-Host '      [PASS] 敏感与垃圾路径检查严格为 0'

# 4c. Assert all *.sh and mvnw are LF-only with no UTF-8 BOM
$shellEntries = @($unpackedFiles | Where-Object { $_.Name -like '*.sh' -or $_.Name -eq 'mvnw' })
if ($shellEntries.Count -eq 0) { throw '解压包内未找到任何 *.sh 或 mvnw 文件' }
foreach ($sh in $shellEntries) {
    $rel = $sh.FullName.Substring($verifyPrefix.Length).Replace('\', '/')
    $bytes = [IO.File]::ReadAllBytes($sh.FullName)
    if ($bytes -contains 13) { throw "解压包脚本包含 CR (0x0D): $rel" }
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 239 -and $bytes[1] -eq 187 -and $bytes[2] -eq 191) {
        throw "解压包脚本包含 UTF-8 BOM: $rel"
    }
}
Write-Host "      [PASS] *.sh 与 mvnw 逐字节 LF/无 BOM 检查通过 ($($shellEntries.Count) 个脚本)"

# 4d. Run check-source.ps1 inside unpacked directory (without .git)
Write-Host '      运行解压目录内的 .\scripts\check-source.ps1...'
Push-Location $verifyAppDir
try {
    & $psExe -NoProfile -ExecutionPolicy Bypass -File '.\scripts\check-source.ps1'
    if ($LASTEXITCODE -ne 0) { throw "解压目录内 check-source.ps1 失败 (exit code $LASTEXITCODE)" }
} finally { Pop-Location }
Write-Host '      [PASS] 解压目录 .\scripts\check-source.ps1 退出码为 0'

# 5. Print final delivery summary
$zipInfo = Get-Item -LiteralPath $zipPath
$sizeMB = [Math]::Round($zipInfo.Length / 1MB, 3)
$sha256 = (Get-FileHash -LiteralPath $zipPath -Algorithm SHA256).Hash

Write-Host ''
Write-Host '[5/5] 干净开发源码包交付摘要'
Write-Host '============================================================'
Write-Host "压缩包路径       : $zipPath"
Write-Host "压缩包大小       : $sizeMB MB ($($zipInfo.Length) bytes)"
Write-Host "包内文件总数     : $($unpackedFiles.Count)"
Write-Host "SHA-256 校验值   : $sha256"
Write-Host "独立解包复验目录 : $verifyAppDir"
Write-Host '============================================================'
