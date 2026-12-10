param([string]$BaseUrl = 'http://127.0.0.1:8080')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
$results = [Collections.Generic.List[object]]::new()
function Request([string]$Method, [string]$Path, $Body = $null) {
    $args = @{Uri=$BaseUrl.TrimEnd('/')+$Path;Method=$Method;TimeoutSec=15;SkipHttpErrorCheck=$true}
    if ($null -ne $Body) { $args.ContentType='application/json; charset=utf-8'; $args.Body=[Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Depth 30 -Compress)) }
    $response = Invoke-WebRequest @args
    $data = if ($response.Headers.'Content-Type' -match 'json') { $response.Content | ConvertFrom-Json -AsHashtable } else { $response.Content }
    return @{Status=[int]$response.StatusCode;Data=$data}
}
function Check([string]$Name, [int]$Expected, $Response) {
    if ($Response.Status -ne $Expected) { throw "$Name expected HTTP $Expected, got $($Response.Status): $($Response.Data | ConvertTo-Json -Depth 10 -Compress)" }
    $results.Add([pscustomobject]@{scenario=$Name;expected=$Expected;actual=$Response.Status;passed=$true})
    Write-Host "PASS $Name HTTP $($Response.Status)"
}
function ValidPayload($Catalog, $Sku) {
    $selections = [ordered]@{}
    foreach ($field in $Catalog.fields) {
        $selections[$field.id] = @($(if ($field.kind -eq 'configuration') { $Sku.configuration[$field.id] } else { $field.options[0].id }))
    }
    return @{category=$Catalog.category;catalogVersion=$Catalog.version;skuId=$Sku.id;selections=$selections}
}
$root = Request GET '/'
Check 'Vue static page' 200 $root
if ($root.Data -notmatch '拾闲') { throw 'Expected built Vue entry page' }
foreach ($api in @('auth','trade','ai')) {
    $response=Request GET "/api/$api/health"
    Check "$api health through Nginx" 200 $response
    if ($response.Data.status -ne 'UP' -or $response.Data.Count -ne 1) { throw 'Health must expose only status' }
}
foreach ($category in @('phone','laptop','pad')) {
    $response=Request GET "/api/trade/catalog?category=$category"
    Check "$category dictionary" 200 $response
    $catalog=$response.Data
    foreach ($sku in $catalog.skus) {
        $response=Request POST '/api/trade/catalog/validate' (ValidPayload $catalog $sku)
        Check "valid $($sku.id)" 200 $response
        if (-not $response.Data.valid) { throw 'Valid SKU unexpectedly rejected' }
    }
    $body=ValidPayload $catalog $catalog.skus[0]
    foreach ($group in $catalog.exclusiveGroups) { $body.selections[$group.fieldId]=@($group.exclusiveOptionId,$group.otherOptionIds[0]) }
    $response=Request POST '/api/trade/catalog/validate' $body
    Check "$category exclusive groups" 422 $response
    if (@($response.Data.errors | Where-Object code -eq 'EXCLUSIVE_OPTIONS').Count -ne 2) { throw 'Expected both exclusive groups to be rejected' }
}
$phone=(Request GET '/api/trade/catalog?category=phone').Data
$body=ValidPayload $phone $phone.skus[0]
$body.selections['phone.storage']=@('laptop.disk.512')
$body.selections['laptop.cpu']=@('laptop.cpu.m5')
$body.skuId='laptop.air_m5.16.512'
$response=Request POST '/api/trade/catalog/validate' $body
Check 'cross-category combination rejected' 422 $response
foreach ($code in @('UNKNOWN_FIELD','INVALID_OPTION','INVALID_SKU')) {
    if ($code -notin $response.Data.errors.code) { throw "Missing rejection code: $code" }
}
$response.Data | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath (Join-Path $projectRoot 'docs/evidence/local/cross-category-rejected.json') -Encoding utf8
$body=@{category='phone';catalogVersion=$phone.version;selections=@{}}
$response=Request POST '/api/trade/catalog/validate' $body
Check 'missing fields with choices' 422 $response
if ($response.Data.errors.Count -ne 10 -or @($response.Data.errors | Where-Object { $_.allowedValues.Count -eq 0 }).Count -ne 0) { throw 'Missing fields must include possible choices' }
$body=ValidPayload $phone $phone.skus[0]; $body.catalogVersion='old'
Check 'stale dictionary version rejected' 422 (Request POST '/api/trade/catalog/validate' $body)
$laptop=(Request GET '/api/trade/catalog?category=laptop').Data
$body=ValidPayload $laptop $laptop.skus[0]; $body.selections['laptop.ram']=@('laptop.ram.24')
Check 'incompatible RAM and disk rejected' 422 (Request POST '/api/trade/catalog/validate' $body)
Check 'unsupported category rejected' 400 (Request GET '/api/trade/catalog?category=tablet')
Check 'missing category rejected' 400 (Request GET '/api/trade/catalog')
$results | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath (Join-Path $projectRoot 'docs/evidence/local/http-stage12.json') -Encoding utf8
Write-Host "All $($results.Count) HTTP checks passed at $BaseUrl."
