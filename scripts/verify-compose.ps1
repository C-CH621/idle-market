param([switch]$FreshProject)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/compose-env.ps1"
$checks=[Collections.Generic.List[object]]::new()
$freshName='idle-market-verify-'+[guid]::NewGuid().ToString('N').Substring(0,8)
$freshCreated=$false; $passed=$false
function Check([string]$Name, [bool]$Passed, $Actual) {
    $checks.Add(@{name=$Name;passed=$Passed;actual=$Actual})
    Write-Host "$(if ($Passed) {'PASS'} else {'FAIL'}) $Name"
    if (-not $Passed) { throw "Compose verification failed: $Name" }
}
function Convert-ToHashtable($Value) {
    if ($null -eq $Value) { return $null }
    if ($Value -is [Collections.IDictionary]) {
        $map = @{}
        foreach ($k in $Value.Keys) { $map[$k] = Convert-ToHashtable $Value[$k] }
        return $map
    }
    if ($Value -is [System.Management.Automation.PSCustomObject]) {
        $map = @{}
        foreach ($p in $Value.PSObject.Properties) { $map[$p.Name] = Convert-ToHashtable $p.Value }
        return $map
    }
    if ($Value -is [Collections.IEnumerable] -and -not ($Value -is [string])) {
        $list = [Collections.Generic.List[object]]::new()
        foreach ($item in $Value) { $list.Add((Convert-ToHashtable $item)) }
        return ,$list.ToArray()
    }
    return $Value
}
function Parse-Json([string]$Text) {
    if ($PSVersionTable.PSVersion.Major -ge 6) { return $Text | ConvertFrom-Json -AsHashtable }
    return Convert-ToHashtable ($Text | ConvertFrom-Json)
}
function Config([string[]]$Files=@('compose.yaml')) {
    $arguments=@('compose'); foreach ($file in $Files) { $arguments+=@('-f',$file) }; $arguments+=@('config','--format','json')
    $result=& docker @arguments
    if ($LASTEXITCODE -ne 0) { throw 'Compose validation failed' }
    return Parse-Json ($result -join "`n")
}
function Fresh([string[]]$Arguments) {
    $prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $result=@(& docker compose -p $freshName @Arguments 2>&1 | ForEach-Object { "$_" }) } finally { $ErrorActionPreference = $prev }
    if ($LASTEXITCODE -ne 0) { throw "Fresh project $($Arguments[0]) failed: $($result -join ' ')" }
    return $result
}
Push-Location $projectRoot
$savedPrefix=$env:IMAGE_PREFIX; $savedTag=$env:RELEASE_TAG; $savedDbPort=$env:DB_PORT; $savedWebPort=$env:WEB_PORT
try {
    $release=Config; $combined=Config @('compose.yaml','compose.build.yaml')
    Check 'release contains exactly five image-only amd64 services' ($release.services.Count -eq 5 -and @($release.services.Values | Where-Object { $_.build -or $_.platform -ne 'linux/amd64' -or -not $_.image }).Count -eq 0) @($release.services.Keys)
    Check 'build overlay adds exactly four applications' (@($combined.services.Values | Where-Object build).Count -eq 4 -and -not $combined.services.db.build) @('web','identity','trade','ai')
    Check 'database image is locked by digest' ($release.services.db.image -match '@sha256:fb96626a24a0a5778f5566e361372c20567dad8f60159357a8425cb2f17d3511$') $release.services.db.image
    $keyOwners=@($release.services.Keys | Where-Object { $release.services[$_].environment -and $release.services[$_].environment.ContainsKey('DEEPSEEK_API_KEY') })
    Check 'model key belongs only to ai and default is empty' ($keyOwners.Count -eq 1 -and $keyOwners[0] -eq 'ai' -and [string]::IsNullOrWhiteSpace([string]$release.services.ai.environment.DEEPSEEK_API_KEY)) 'ai only; blank value'
    Check 'database credentials remain with owning services' (-not $release.services.ai.environment.ContainsKey('TRADE_DB_PASSWORD') -and -not $release.services.trade.environment.ContainsKey('IDENTITY_DB_PASSWORD') -and -not $release.services.identity.environment.ContainsKey('TRADE_DB_PASSWORD')) 'schema-specific JDBC accounts'
    $raw=Get-Content -LiteralPath compose.yaml -Raw
    Check 'no hard-coded container or external volume names' ($raw -notmatch '(?m)^\s+container_name:|(?m)^\s+external:|(?m)^\s{4}name:') 'Compose scopes network and volume by project'
    $env:IMAGE_PREFIX='example.invalid/course/'; $env:RELEASE_TAG='verify-marker'
    $marker=Config
    foreach($service in @('web','identity','trade','ai')) { Check "$service image variable composition" ($marker.services[$service].image -eq "example.invalid/course/${service}:verify-marker") $marker.services[$service].image }
    $env:IMAGE_PREFIX=$savedPrefix; $env:RELEASE_TAG=$savedTag
    $states=@(& docker compose ps --format json | Where-Object { $_ -and $_.Trim().StartsWith('{') } | ForEach-Object { Parse-Json $_ })
    Check 'all five running services are healthy' ($states.Count -eq 5 -and @($states | Where-Object { $_.Health -ne 'healthy' -or $_.State -ne 'running' }).Count -eq 0) @($states | Select-Object Service,State,Health)
    if ($FreshProject) {
        # Dedicated test project and ports; the original project's volume is never removed.
        $existing=@(& docker volume ls --filter "label=com.docker.compose.project=$freshName" --format '{{.Name}}')
        Check 'fresh project has no existing volume' ($existing.Count -eq 0) $freshName
        $env:DB_PORT='25432'; $env:WEB_PORT='18080'; $freshCreated=$true
        $null=Fresh @('up','-d','--wait','--wait-timeout','180','db')
        $sql="SELECT count(*) FROM pg_namespace WHERE nspname IN ('identity','trade');"
        $prevSqlEap=$ErrorActionPreference; $ErrorActionPreference='Continue'
        try { $empty=@($sql | & docker compose -p $freshName exec -T db su - omm -c 'gsql -X -d postgres -p 5432 -tA' 2>&1 | ForEach-Object { "$_" }) } finally { $ErrorActionPreference=$prevSqlEap }
        if ($LASTEXITCODE -ne 0) { throw "Fresh project exec failed: $($empty -join ' ')" }
        Check 'new database starts with zero business schemas' (@($empty | Where-Object { $_.Trim() -eq '0' }).Count -eq 1) $empty
        $volumeNames=Fresh @('volumes','-q')
        $checks.Add(@{name='fresh generated volume';passed=$true;actual=$volumeNames})
        $init=Fresh @('exec','-T','db','bash','/project-db/init.sh')
        Check 'fresh database initializes all four migrations' (@($init | Where-Object { $_ -like 'APPLIED V*' }).Count -eq 4) $init
        $null=Fresh @('up','-d','--no-build','--wait','--wait-timeout','180')
        & "$PSScriptRoot/smoke.ps1" -BaseUrl 'http://127.0.0.1:18080' -Mode Template -ConcurrencyRounds 1 -EvidenceName 'stage7-fresh-smoke'
        Check 'image-only fresh project passes public HTTP regression' $true 'http://127.0.0.1:18080; one new race item'
    }
    $passed=$true
} finally {
    if ($freshCreated) {
        $cleanup=Fresh @('down','--volumes')
        $checks.Add(@{name='owned fresh project cleanup';passed=$true;actual=$cleanup})
    }
    $env:IMAGE_PREFIX=$savedPrefix; $env:RELEASE_TAG=$savedTag; $env:DB_PORT=$savedDbPort; $env:WEB_PORT=$savedWebPort
    @{passed=$passed;freshProject=[bool]$FreshProject;projectName=$freshName;checks=@($checks.ToArray())} | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath (Join-Path $projectRoot 'docs/evidence/local/stage7-compose-verification.json') -Encoding utf8
    Pop-Location
}
