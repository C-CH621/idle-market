param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [switch]$RunReal,
    [ValidateSet('phone','laptop','pad')][string[]]$Categories = @('phone','laptop','pad'),
    [ValidateSet('drafts','quotes')][string[]]$Operations = @('drafts','quotes'),
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]*\.json$')][string]$EvidenceName = 'deepseek-real.json'
)
$ErrorActionPreference = 'Stop'
if (-not $RunReal) { throw 'Manual step only: configure your key in local .env, restart ai, then pass -RunReal to run the two paid network scenarios.' }
. "$PSScriptRoot/env.ps1"
. "$PSScriptRoot/stage3-http.ps1"
$credentials = @{username=('ds_' + [guid]::NewGuid().ToString('N').Substring(0,12));password=('Local-realcheck-' + [guid]::NewGuid().ToString('N'))}
$null = Invoke-MarketApi POST '/api/auth/register' $credentials '' '' 201
$account = (Invoke-MarketApi POST '/api/auth/login' $credentials).Data
$credentials = $null; $token = $account.accessToken
$records = [Collections.Generic.List[object]]::new(); $passed = $true
foreach ($category in $Categories) {
    $catalog = (Invoke-MarketApi GET "/api/trade/catalog?category=$category").Data
    $sku = $catalog.skus[0]; $selections = [ordered]@{}
    foreach ($field in $catalog.fields) { $selections[$field.id] = @($(if ($field.kind -eq 'configuration') { $sku.configuration[$field.id] } else { $field.options[0].id })) }
    if ($category -eq 'phone') {
        $selections['phone.repair'] = @('phone.repair.unknown'); $selections['phone.defects'] = @('phone.defects.frame_dent'); $selections['phone.accessories'] = @('phone.accessories.cable')
    } elseif ($category -eq 'pad') {
        $selections['pad.repair'] = @('pad.repair.unknown'); $selections['pad.accessories'] = @('pad.accessories.stylus')
    } else { $selections['laptop.keyboard'] = @('laptop.keyboard.unknown') }
    $selection = @{category=$category;catalogVersion=$catalog.version;skuId=$sku.id;selections=$selections}
    foreach ($operation in $Operations) {
        $requestId = [guid]::NewGuid().ToString(); $timer = [Diagnostics.Stopwatch]::StartNew()
        $entry = [ordered]@{category=$category;skuId=$sku.id;operation=$operation;requestId=$requestId;passed=$false}
        try {
            $response = Invoke-WebRequest -Uri ($BaseUrl.TrimEnd('/') + "/api/ai/$operation") -Method POST -TimeoutSec 35 -SkipHttpErrorCheck -ContentType 'application/json; charset=utf-8' -Headers @{Authorization="Bearer $token";'X-Request-Id'=$requestId} -Body ([Text.Encoding]::UTF8.GetBytes(($selection | ConvertTo-Json -Depth 20 -Compress)))
            if ([int]$response.StatusCode -ne 200) { throw "HTTP $([int]$response.StatusCode)" }
            $data = $response.Content | ConvertFrom-Json -AsHashtable
            $entry.model=$data.model; $entry.promptVersion=$data.promptVersion; $entry.generationSource=$data.generationSource; $entry.reason=$data.reason
            $entry.passed=($data.requestId -eq $requestId -and $data.generationSource -eq $(if ($operation -eq 'drafts') {'AI'} else {'AI_TOOL'}))
            if ($operation -eq 'quotes') {
                $entry.quote=$data.quote
                $expectedMedian = switch ($category) { 'phone' {420000} 'pad' {640000} default {700000} }
                $expectedQ25 = switch ($category) { 'phone' {410000} 'pad' {630000} default {680000} }
                $expectedQ75 = switch ($category) { 'phone' {430000} 'pad' {650000} default {720000} }
                $entry.passed=($entry.passed -and $data.quote.source -eq 'SIMULATED' -and $data.quote.count -eq 5 -and
                    $data.quote.medianFen -eq $expectedMedian -and
                    $data.quote.q25Fen -eq $expectedQ25 -and
                    $data.quote.q75Fen -eq $expectedQ75 -and
                    $data.quote.asOf -eq '2026-12-06' -and $data.quote.sampleVersion -eq '2026.12.06-v1' -and
                    $data.quote.match.skuId -eq $sku.id)
            } else {
                $entry.passed=($entry.passed -and $data.title.Contains($sku.label))
                if ($category -eq 'phone') { $entry.passed=($entry.passed -and $data.description.Contains('边框磕碰') -and $data.description.Contains('数据线') -and $data.description.Contains('维修情况：未知')) }
                elseif ($category -eq 'pad') { $entry.passed=($entry.passed -and $data.description.Contains('手写笔') -and $data.description.Contains('维修情况：未知')) }
                else { $entry.passed=($entry.passed -and $data.description.Contains('键盘') -and $data.description.Contains('未知')) }
            }
        } catch { $entry.reason='REQUEST_FAILED'; Write-Host "$category $operation request did not complete; inspect the local service status using requestId=$requestId." }
        finally { $timer.Stop(); $entry.elapsedMs=$timer.ElapsedMilliseconds; $records.Add($entry) }
        if (-not $entry.passed) { $passed=$false }
        Write-Host "$category $operation passed=$($entry.passed) source=$($entry.generationSource) reason=$($entry.reason) requestId=$requestId"
    }
}
@{networkTest='DeepSeek real acceptance, no automatic retry';thinking='disabled';passed=$passed;results=$records} | ConvertTo-Json -Depth 20 | Set-Content -LiteralPath (Join-Path $projectRoot "docs/evidence/local/$EvidenceName") -Encoding utf8
if (-not $passed) { throw "Real AI acceptance did not fully pass. Redacted results: docs/evidence/local/$EvidenceName. Template/statistics fallback does not count as real AI success." }
Write-Host "PASS $($Categories.Count) category scenario(s), $($Operations.Count) operation(s) each. No listings or orders were published."
