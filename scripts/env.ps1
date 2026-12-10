# Dot-source in each new PowerShell: . ./scripts/env.ps1
$projectRoot = Split-Path -Parent $PSScriptRoot
foreach ($directory in @('db','data','scripts','docs','docs/evidence/local','stage','dist','verify','.local/tmp','.local/npm','.local/maven','.local/m2')) {
    New-Item -ItemType Directory -Force -Path (Join-Path $projectRoot $directory) | Out-Null
}
$env:TEMP = Join-Path $projectRoot '.local/tmp'
$env:TMP = $env:TEMP
$env:npm_config_cache = Join-Path $projectRoot '.local/npm'
$env:MAVEN_USER_HOME = Join-Path $projectRoot '.local/maven'
if (-not $env:JAVA_HOME -and (Test-Path 'D:/JAVA_JDK/bin/java.exe')) { $env:JAVA_HOME = 'D:/JAVA_JDK' }
if ($env:JAVA_HOME) { $env:PATH = "$env:JAVA_HOME\bin;$env:PATH" }
# Project-local npm, for machines where only node.exe is on PATH.
if (Test-Path (Join-Path $projectRoot '.local/tools/bin/npm.cmd')) {
    $env:PATH = "$(Join-Path $projectRoot '.local/tools/bin');$env:PATH"
}
