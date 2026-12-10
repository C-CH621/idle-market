$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
docker version
if ($LASTEXITCODE -ne 0) { throw 'Docker Client/Server check failed' }
docker compose version
docker info --format '{{.OSType}}'
git --version
java -version
if ($LASTEXITCODE -ne 0) { throw 'Set JAVA_HOME to a working JDK 21' }
node --version
npm.cmd --version
& "$projectRoot/mvnw.cmd" -version
if ($LASTEXITCODE -ne 0) { throw 'Maven Wrapper check failed' }
