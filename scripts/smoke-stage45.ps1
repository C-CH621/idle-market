param([string]$BaseUrl = 'http://127.0.0.1:8080', [switch]$CheckOfflineAi)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
. "$PSScriptRoot/stage3-http.ps1"
$checks = [Collections.Generic.List[object]]::new()
function Assert-Stage45([bool]$Condition, [string]$Scenario) {
    if (-not $Condition) { throw "FAIL $Scenario" }
    $checks.Add(@{scenario=$Scenario;passed=$true}); Write-Host "PASS $Scenario"
}
function Selection-Body([string]$Category, [int]$SkuIndex = 0) {
    $catalog = (Invoke-MarketApi GET "/api/trade/catalog?category=$Category").Data
    $sku = $catalog.skus[$SkuIndex]; $selections = [ordered]@{}
    foreach ($field in $catalog.fields) {
        $selections[$field.id] = @($(if ($field.kind -eq 'configuration') { $sku.configuration[$field.id] } else { $field.options[0].id }))
    }
    return @{category=$Category;catalogVersion=$catalog.version;skuId=$sku.id;selections=$selections}
}
function Assert-Quote($Quote, [int]$Count, $Median, $Q25, $Q75, [string]$Name) {
    Assert-Stage45 ($Quote.count -eq $Count -and $Quote.medianFen -eq $Median -and $Quote.q25Fen -eq $Q25 -and $Quote.q75Fen -eq $Q75) "$Name count and integer Fen"
    Assert-Stage45 ($Quote.source -eq 'SIMULATED' -and $Quote.asOf -eq '2026-12-06' -and $Quote.sampleVersion -eq '2026.12.06-v1') "$Name fixed provenance"
    foreach ($field in @('medianFen','q25Fen','q75Fen')) { if (-not $Quote.ContainsKey($field)) { throw "Missing price field: $field" } }
}
$credentials = @{username=('s45_' + [guid]::NewGuid().ToString('N').Substring(0,12));password=('Local-test-' + [guid]::NewGuid().ToString('N'))}
$null = Invoke-MarketApi POST '/api/auth/register' $credentials '' '' 201
$account = (Invoke-MarketApi POST '/api/auth/login' $credentials).Data
$credentials = $null; $token = $account.accessToken
$phone = Selection-Body phone; $laptop = Selection-Body laptop; $other = Selection-Body laptop 1; $pad = Selection-Body pad; $padOther = Selection-Body pad 1
$phone.selections['phone.repair'] = @('phone.repair.unknown')
$phone.selections['phone.defects'] = @('phone.defects.frame_dent')
$phone.selections['phone.accessories'] = @('phone.accessories.cable')
foreach ($case in @(@{Name='phone';Body=$phone;Median=420000;Q25=410000;Q75=430000;Count=5},
                    @{Name='laptop';Body=$laptop;Median=700000;Q25=680000;Q75=720000;Count=5},
                    @{Name='laptop different memory';Body=$other;Median=$null;Q25=$null;Q75=$null;Count=2},
                    @{Name='pad';Body=$pad;Median=640000;Q25=630000;Q75=650000;Count=5},
                    @{Name='pad different spec';Body=$padOther;Median=$null;Q25=$null;Q75=$null;Count=2})) {
    $card = (Invoke-MarketApi POST '/api/trade/quotes' $case.Body $token).Data
    Assert-Quote $card.quote $case.Count $case.Median $case.Q25 $case.Q75 $case.Name
    Assert-Stage45 ($card.generationSource -eq 'STATISTICS') "$($case.Name) direct statistics"
    if ($CheckOfflineAi) {
        # Run only after start-local.ps1 -OfflineAi; the expected reason proves no model was called.
        $aiCard = (Invoke-MarketApi POST '/api/ai/quotes' $case.Body $token).Data
        Assert-Quote $aiCard.quote $case.Count $case.Median $case.Q25 $case.Q75 "$($case.Name) offline agent"
        Assert-Stage45 ($aiCard.generationSource -eq 'STATISTICS' -and $aiCard.reason -eq 'MODEL_NOT_CONFIGURED') "$($case.Name) offline model fallback"
    }
}
$template = (Invoke-MarketApi POST '/api/trade/drafts/template' $phone $token).Data
Assert-Stage45 ($template.generationSource -eq 'TEMPLATE' -and $template.label -eq '模板草稿' -and $template.description.Contains('维修情况：未知') -and $template.description.Contains('边框磕碰') -and $template.description.Contains('数据线')) 'phone template retains all disclosures'
if ($CheckOfflineAi) {
    $draft = (Invoke-MarketApi POST '/api/ai/drafts' $phone $token).Data
    Assert-Stage45 ($draft.generationSource -eq 'TEMPLATE' -and $draft.reason -eq 'MODEL_NOT_CONFIGURED' -and $draft.description -eq $template.description) 'offline AI draft equals trade template'
    $null = Invoke-MarketApi POST '/api/ai/quotes' @{category='phone'} $token '' 422
    Assert-Stage45 $true 'AI asks for missing selections before model use'
}
$null = Invoke-MarketApi POST '/api/trade/quotes' $phone '' '' 401
Assert-Stage45 $true 'public fallback requires JWT'
$null = Invoke-MarketApi POST '/api/trade/quotes' @{category='phone'} $token '' 422
Assert-Stage45 $true 'fallback validates selections'
$blocked = Invoke-WebRequest -Uri ($BaseUrl.TrimEnd('/') + '/internal/quotes') -Method POST -ContentType 'application/json' -Body '{}' -SkipHttpErrorCheck
Assert-Stage45 ([int]$blocked.StatusCode -eq 404) 'Nginx does not expose internal routes'
@{mode=$(if ($CheckOfflineAi) {'AI key explicitly disabled'} else {'trade fallback only'});checks=$checks} | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath (Join-Path $projectRoot 'docs/evidence/local/smoke-stage45.json') -Encoding utf8
Write-Host "All $($checks.Count) local stage 4-5 HTTP checks passed. No listings or orders were created."
