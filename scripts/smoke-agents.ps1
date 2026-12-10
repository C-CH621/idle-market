param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [ValidateSet('Template','Online')][string]$Mode = 'Template',
    [switch]$WithCompose,
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]*$')][string]$EvidenceName = 'stage7-agents'
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
. "$PSScriptRoot/env.ps1"
if ($WithCompose) { . "$PSScriptRoot/compose-env.ps1" -Online:($Mode -eq 'Online') }
$BaseUrl = $BaseUrl.TrimEnd('/')
$checks = [Collections.Generic.List[object]]::new()
$traceIds = [Collections.Generic.List[string]]::new()
$summary = [ordered]@{}
$startedAt = [DateTimeOffset]::Now.ToString('o')
$failure = $null
$evidencePath = Join-Path $projectRoot "docs/evidence/local/$EvidenceName.json"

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
    if ($null -eq $Text -or $Text.Trim().Length -eq 0) { return $null }
    if ($PSVersionTable.PSVersion.Major -ge 6) { return $Text | ConvertFrom-Json -AsHashtable }
    return Convert-ToHashtable ($Text | ConvertFrom-Json)
}
function Save-Evidence {
    [ordered]@{
        startedAt = $startedAt
        finishedAt = [DateTimeOffset]::Now.ToString('o')
        baseUrl = $BaseUrl
        mode = $Mode
        withCompose = [bool]$WithCompose
        passed = ($null -eq $failure)
        failure = $failure
        checkCount = $checks.Count
        summary = $summary
        checks = @($checks.ToArray())
    } | ConvertTo-Json -Depth 35 | Set-Content -LiteralPath $evidencePath -Encoding utf8
}
function Record([string]$Name, $Expected, $Actual, [bool]$Passed, [string]$RequestId = '') {
    if (-not $RequestId) { $RequestId = $script:lastRequestId }
    $checks.Add([ordered]@{name=$Name;requestId=$RequestId;expected=$Expected;actual=$Actual;passed=$Passed})
    $expectedText = ConvertTo-Json -InputObject $Expected -Depth 10 -Compress
    $actualText = ConvertTo-Json -InputObject $Actual -Depth 10 -Compress
    Write-Host "$(if ($Passed) {'PASS'} else {'FAIL'}) $Name requestId=$RequestId expected=$expectedText actual=$actualText"
    if (-not $Passed) { throw "Agent check failed: $Name (see redacted evidence: $evidencePath)" }
}

$script:sharedHttp = [Net.Http.HttpClient]::new()
$script:sharedHttp.Timeout = [TimeSpan]::FromSeconds(40)
function Call([string]$Name, [string]$Method, [string]$Path, $Body=$null, [string]$Token='', [string]$Key='', [int]$Expected=200) {
    $id = [guid]::NewGuid().ToString()
    $script:lastRequestId = $id
    $req = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), ($BaseUrl + $Path))
    $req.Headers.Add('X-Request-Id', $id)
    if ($Token) { $req.Headers.Add('Authorization', "Bearer $Token") }
    if ($Key) { $req.Headers.Add('Idempotency-Key', $Key) }
    if ($null -ne $Body) {
        $jsonBody = $Body | ConvertTo-Json -Depth 30 -Compress
        $req.Content = [Net.Http.StringContent]::new($jsonBody, [Text.Encoding]::UTF8, 'application/json')
    }
    $timer = [Diagnostics.Stopwatch]::StartNew()
    $response = $script:sharedHttp.SendAsync($req).GetAwaiter().GetResult()
    $contentBytes = $response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
    $contentText = [Text.Encoding]::UTF8.GetString($contentBytes)
    $timer.Stop(); $data = $null
    try { $data = Parse-Json $contentText } catch {}
    $receivedId = ''
    $headerVals = $null
    if ($response.Headers.TryGetValues('X-Request-Id', [ref]$headerVals)) { $receivedId = ($headerVals -join ',') }
    $status = [int]$response.StatusCode
    $response.Dispose(); $req.Dispose()
    $matched = $receivedId -eq $id -and ($null -eq $data -or -not ($data -is [Collections.IDictionary]) -or -not $data['requestId'] -or $data['requestId'] -eq $id)
    $code = if ($data -is [Collections.IDictionary]) { $data['code'] } else { $null }
    Record $Name @{status=$Expected;traceMatches=$true} @{status=$status;traceMatches=$matched;elapsedMs=$timer.ElapsedMilliseconds;code=$code} ($status -eq $Expected -and $matched) $id
    return @{Data=$data;Status=$status;RequestId=$id;ElapsedMs=$timer.ElapsedMilliseconds}
}
function Clone($Object) { return Parse-Json ($Object | ConvertTo-Json -Depth 30) }
function Compose([string[]]$Arguments) {
    $prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $output = @(& docker compose @Arguments 2>&1 | ForEach-Object { "$_" }) } finally { $ErrorActionPreference = $prev }
    if ($LASTEXITCODE -ne 0) { throw "docker compose $($Arguments[0]) failed: $($output -join ' ')" }
    return $output
}
function Wait-Public([string]$Api) {
    $timer = [Diagnostics.Stopwatch]::StartNew(); $ready = $false; $id = ''
    $probeClient = [Net.Http.HttpClient]::new(); $probeClient.Timeout = [TimeSpan]::FromSeconds(3)
    try {
        while ($timer.Elapsed.TotalSeconds -lt 120) {
            try {
                $id = [guid]::NewGuid().ToString()
                $req = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get, "$BaseUrl/api/$Api/health")
                $req.Headers.Add('X-Request-Id', $id)
                $r = $probeClient.SendAsync($req).GetAwaiter().GetResult()
                $txt = [Text.Encoding]::UTF8.GetString($r.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult())
                $code = [int]$r.StatusCode; $r.Dispose(); $req.Dispose()
                if ($code -eq 200 -and (Parse-Json $txt).status -eq 'UP') { $ready = $true; break }
            } catch {}
            Start-Sleep -Milliseconds 300
        }
    } finally { $probeClient.Dispose() }
    Record "$Api public readiness" 'UP within 120s' @{ready=$ready;elapsedMs=$timer.ElapsedMilliseconds} $ready $id
}
function Wait-AiHealthy {
    $timer = [Diagnostics.Stopwatch]::StartNew(); $healthy = $false
    while ($timer.Elapsed.TotalSeconds -lt 120) {
        $ps = @(& docker compose ps --format json ai 2>&1 | Where-Object { $_ -and "$_".Trim().StartsWith('{') } | ForEach-Object { Parse-Json "$_" })
        if ($ps.Count -eq 1 -and $ps[0].State -eq 'running' -and $ps[0].Health -eq 'healthy') { $healthy = $true; break }
        Start-Sleep -Milliseconds 500
    }
    Record 'A4 ai container healthy after start' 'running + healthy' @{healthy=$healthy;elapsedMs=$timer.ElapsedMilliseconds} $healthy
}
function Selection([string]$Category) {
    $catalog = (Call "catalog $Category" GET "/api/trade/catalog?category=$Category").Data
    $sku = $catalog.skus[0]; $selections = [ordered]@{}
    foreach ($field in $catalog.fields) { $selections[$field.id] = @($(if ($field.kind -eq 'configuration') { $sku.configuration[$field.id] } else { $field.options[0].id })) }
    if ($Category -eq 'phone') {
        $selections['phone.repair'] = @('phone.repair.unknown')
        $selections['phone.defects'] = @('phone.defects.frame_dent')
        $selections['phone.accessories'] = @('phone.accessories.cable')
    } elseif ($Category -eq 'pad') {
        $selections['pad.condition'] = @('pad.condition.light')
        $selections['pad.repair'] = @('pad.repair.unknown')
        $selections['pad.defects'] = @('pad.defects.bright_pixel')
        $selections['pad.accessories'] = @('pad.accessories.stylus')
    } else {
        $selections['laptop.keyboard'] = @('laptop.keyboard.unknown')
    }
    return @{category=$Category;catalogVersion=$catalog.version;skuId=$sku.id;selections=$selections}
}

Push-Location $projectRoot
try {
    if ($Mode -eq 'Template' -and $WithCompose) {
        $null = Compose @('up','-d','--no-build','--wait','--wait-timeout','120','ai')
    }

    # 0. Verify all new internal endpoints remain hidden (404) via public gateway
    $null = Call 'A0 internal market search hidden' POST '/internal/market/search' @{} '' '' 404
    $null = Call 'A0 internal quotes factors hidden' POST '/internal/quotes/factors' @{} '' '' 404
    $null = Call 'A0 internal market comp hidden' POST '/internal/market/comp' @{} '' '' 404
    $null = Call 'A0 internal catalog summary hidden' GET '/internal/catalog/summary' $null '' '' 404

    $suffix = [guid]::NewGuid().ToString('N').Substring(0,10)
    $accounts = @{}
    foreach ($role in @('seller','buyer')) {
        $cred = @{username="ag7_${suffix}_$role";password=('Local-agent-'+[guid]::NewGuid().ToString('N'))}
        $null = Call "$role register" POST '/api/auth/register' $cred '' '' 201
        $accounts[$role] = (Call "$role login" POST '/api/auth/login' $cred).Data
    }
    $cred = $null
    $seller = $accounts.seller.accessToken
    $buyer = $accounts.buyer.accessToken

    $phone = Selection phone
    $laptop = Selection laptop
    $pad = Selection pad

    # 1. Seller multi-style drafts (objective / sincere / concise) + pre-publish compliance audit (PASS + WARN)
    $expectedDraftSource = if ($Mode -eq 'Online') { 'AI' } else { 'TEMPLATE' }
    $draftMap = @{}
    foreach ($style in @('objective','sincere','concise')) {
        $reqBody = Clone $phone
        $reqBody.style = $style
        $resp = Call "A1 draft style=$style" POST '/api/ai/drafts' $reqBody $seller
        $d = $resp.Data
        $traceIds.Add($resp.RequestId)
        $draftMap[$style] = $d
        $factsOk = $d.description.Contains('维修情况：未知') -and $d.description.Contains('边框磕碰') -and $d.description.Contains('数据线')
        $styleOk = $d.style -eq $style -and $d.generationSource -eq $expectedDraftSource -and ($Mode -eq 'Online' -or $d.reason -eq 'MODEL_NOT_CONFIGURED') -and $factsOk -and ($null -ne $d.auditHints)
        Record "A1 draft style=$style facts and metadata" @{style=$style;source=$expectedDraftSource;factsRetained=$true} @{style=$d.style;source=$d.generationSource;reason=$d.reason;title=$d.title;auditHintCount=@($d.auditHints).Count;factsRetained=$factsOk} $styleOk $resp.RequestId
    }
    $distinctTitles = @($draftMap.Values | ForEach-Object { $_.title } | Select-Object -Unique)
    $distinctDescs = @($draftMap.Values | ForEach-Object { $_.description } | Select-Object -Unique)
    Record 'A1 three styles produce distinct copy' @{distinctTitles=3;distinctDescriptions=3} @{distinctTitles=$distinctTitles.Count;distinctDescriptions=$distinctDescs.Count} ($distinctTitles.Count -eq 3 -and $distinctDescs.Count -eq 3)

    # Audit PASS case
    $expectedAuditSource = if ($Mode -eq 'Online') { 'AI_AUDIT' } else { 'RULES' }
    $passAuditReq = Clone $phone
    $passAuditReq.title = $draftMap['sincere'].title
    $passAuditReq.description = $draftMap['sincere'].description
    $passAuditReq.priceFen = 420000
    $passAudit = Call 'A1 audit normal copy PASS' POST '/api/ai/drafts/audit' $passAuditReq $seller
    $traceIds.Add($passAudit.RequestId)
    $pa = $passAudit.Data
    $passWarns = @($pa.items | Where-Object { $_.level -eq 'WARN' })
    $passTraceTools = @($pa.trace | ForEach-Object { $_.tool })
    $passOk = ($pa.passed -eq $true) -and ($passWarns.Count -eq 0) -and ($pa.generationSource -eq $expectedAuditSource) -and ('get_facts' -in $passTraceTools) -and ('get_mock_quote' -in $passTraceTools)
    Record 'A1 audit PASS checks' @{passed=$true;warnCount=0;source=$expectedAuditSource;tools=@('get_facts','get_mock_quote')} @{passed=$pa.passed;warnCount=$passWarns.Count;source=$pa.generationSource;reason=$pa.reason;tools=$passTraceTools;summary=$pa.summary} $passOk $passAudit.RequestId

    # Audit WARN case (contradictory unknown/defect/accessory + extreme price deviation)
    $warnAuditReq = Clone $phone
    $warnAuditReq.title = 'iPhone 17 全新未拆 个人自用'
    $warnAuditReq.description = '无维修，外观完美无瑕，附带充电头原盒，欢迎下单。'
    $warnAuditReq.priceFen = 900000
    $warnAudit = Call 'A1 audit contradictory copy WARN' POST '/api/ai/drafts/audit' $warnAuditReq $seller
    $traceIds.Add($warnAudit.RequestId)
    $wa = $warnAudit.Data
    $warnFields = @($wa.items | Where-Object { $_.level -eq 'WARN' } | ForEach-Object { $_.field } | Select-Object -Unique)
    $warnOk = ($wa.passed -eq $false) -and ('defects' -in $warnFields) -and ('unknown' -in $warnFields) -and ('accessories' -in $warnFields) -and ('price' -in $warnFields) -and (@($wa.trace).Count -ge 2)
    Record 'A1 audit WARN checks' @{passed=$false;requiredWarnFields=@('defects','unknown','accessories','price')} @{passed=$wa.passed;warnFields=$warnFields;itemCount=@($wa.items).Count;summary=$wa.summary} $warnOk $warnAudit.RequestId

    # 2. Publish 3 diverse active listings (phone/laptop/pad) so marketComp & buyer advisor operate on real ON_SALE listings
    $phoneListingBody = Clone $phone
    $phoneListingBody.title = "$($draftMap['objective'].title) 选机实测A $suffix"
    $phoneListingBody.description = $draftMap['objective'].description
    $phoneListingBody.priceFen = 388000 # below 420000 median -> bargain!
    $phoneListing = (Call 'A2 publish phone listing' POST '/api/trade/listings' $phoneListingBody $seller '' 201).Data

    $laptopListingBody = Clone $laptop
    $laptopListingBody.title = "MacBook Air 13 (M5, 16 GB / 512 GB) 轻薄办公 $suffix"
    $laptopListingBody.description = '个人自用 MacBook Air 13，键盘状态：未知，未发现明显瑕疵，无配件，支持当面验机交付。'
    $laptopListingBody.priceFen = 700000
    $laptopListing = (Call 'A2 publish laptop listing' POST '/api/trade/listings' $laptopListingBody $seller '' 201).Data

    $padListingBody = Clone $pad
    $padListingBody.title = "iPad Pro 11 (M5, 12 GB / 256 GB Wi-Fi) 含手写笔 $suffix"
    $padListingBody.description = '轻度使用 iPad Pro 11，屏幕亮点已说明，维修情况：未知，附带手写笔，支持当面验机。'
    $padListingBody.priceFen = 590000
    $padListing = (Call 'A2 publish pad listing' POST '/api/trade/listings' $padListingBody $seller '' 201).Data

    # 2b. Seller multi-tool pricing diagnostics (strategy + factors + marketComp + trace)
    $quoteResp = Call 'A2 multi-tool quote diagnostics' POST '/api/ai/quotes' $phone $seller
    $traceIds.Add($quoteResp.RequestId)
    $qd = $quoteResp.Data
    $expectedQuoteSource = if ($Mode -eq 'Online') { 'AI_TOOL' } else { 'STATISTICS' }
    $quoteTools = @($qd.trace | ForEach-Object { $_.tool })
    $strategyOk = $null -ne $qd.strategy -and $qd.strategy.quickSellFen -eq 410000 -and $qd.strategy.balancedFen -eq 420000 -and $qd.strategy.patientFen -eq 430000
    $factorsOk = $null -ne $qd.factors -and $null -ne $qd.factors.baselineMedianFen -and @($qd.factors.conditionLadder).Count -ge 3 -and @($qd.factors.defectLadder).Count -ge 4
    $compOk = $null -ne $qd.marketComp -and $qd.marketComp.activeCount -ge 1 -and $null -ne $qd.marketComp.minPriceFen -and $qd.marketComp.minPriceFen -le 388000
    $traceOk = ('get_mock_quote' -in $quoteTools) -and ('get_price_factors' -in $quoteTools) -and ('get_active_market_comp' -in $quoteTools)
    $quoteAllOk = ($qd.generationSource -eq $expectedQuoteSource) -and ($qd.quote.medianFen -eq 420000) -and $strategyOk -and $factorsOk -and $compOk -and $traceOk
    Record 'A2 multi-tool quote strategy/factors/marketComp/trace' @{
        source=$expectedQuoteSource;medianFen=420000;strategy=@{quick=410000;balanced=420000;patient=430000};minCompActive=1;tools=@('get_mock_quote','get_price_factors','get_active_market_comp')
    } @{
        source=$qd.generationSource;reason=$qd.reason;medianFen=$qd.quote.medianFen;strategy=$qd.strategy;baselineMedianFen=$qd.factors.baselineMedianFen;conditionLadderCount=@($qd.factors.conditionLadder).Count;defectLadderCount=@($qd.factors.defectLadder).Count;marketComp=$qd.marketComp;tools=$quoteTools
    } $quoteAllOk $quoteResp.RequestId

    # 3. Buyer AI Selection & Inspection Advisor Agent
    $expectedAdvisorSource = if ($Mode -eq 'Online') { 'AI_AGENT' } else { 'RULE_BASED' }
    $advisorReq = @{
        query = '预算 4500 元以内想买一台 iPhone 17，帮我对比当前在售行情性价比，并给出线下验机清单'
        preferredCategory = 'phone'
        maxBudgetFen = 450000
        history = @()
    }
    $advResp = Call 'A3 buyer advisor phone query' POST '/api/ai/advisor' $advisorReq $buyer
    $traceIds.Add($advResp.RequestId)
    $ad = $advResp.Data
    $advTools = @($ad.trace | ForEach-Object { $_.tool })
    $recs = @($ad.recommendations)
    $matchedPhoneRec = @($recs | Where-Object { $_.listingId -eq $phoneListing.listingId })
    $topRec = if ($matchedPhoneRec.Count -gt 0) { $matchedPhoneRec[0] } elseif ($recs.Count -gt 0) { $recs[0] } else { $null }
    $checklistJoined = if ($null -ne $topRec) { (@($topRec.inspectionChecklist) -join ' ') } else { '' }
    $risksJoined = if ($null -ne $topRec) { (@($topRec.riskAlerts) -join ' ') } else { '' }
    $checklistTargetsDefects = $checklistJoined.Contains('边框') -or $checklistJoined.Contains('维修') -or $checklistJoined.Contains('磕碰') -or $risksJoined.Contains('边框磕碰') -or $risksJoined.Contains('维修')
    $advOk = ($ad.generationSource -eq $expectedAdvisorSource) -and ($Mode -eq 'Online' -or $ad.reason -eq 'MODEL_NOT_CONFIGURED') `
        -and ($recs.Count -ge 1) -and ($matchedPhoneRec.Count -eq 1) `
        -and ($null -ne $topRec.medianFen) -and ($topRec.medianFen -eq 420000) -and ($topRec.priceFen -eq 388000) `
        -and (-not [string]::IsNullOrWhiteSpace($topRec.valueVerdict)) -and (-not [string]::IsNullOrWhiteSpace($topRec.valueBadge)) `
        -and (@($topRec.inspectionChecklist).Count -ge 2) -and $checklistTargetsDefects `
        -and ('get_catalog_summary' -in $advTools) -and ('search_active_listings' -in $advTools) -and ('get_mock_quote' -in $advTools)
    Record 'A3 buyer advisor grounded phone card, valueVerdict, checklist and trace' @{
        source=$expectedAdvisorSource;matchedListingId=$phoneListing.listingId;priceFen=388000;medianFen=420000;hasVerdict=$true;hasTargetedChecklist=$true;tools=@('get_catalog_summary','search_active_listings','get_mock_quote')
    } @{
        source=$ad.generationSource;reason=$ad.reason;recCount=$recs.Count;matchedCount=$matchedPhoneRec.Count;priceFen=$topRec.priceFen;medianFen=$topRec.medianFen;valueVerdict=$topRec.valueVerdict;valueBadge=$topRec.valueBadge;riskAlerts=$topRec.riskAlerts;checklistCount=@($topRec.inspectionChecklist).Count;tools=$advTools
    } $advOk $advResp.RequestId

    # Multi-turn follow-up for pad/laptop
    $padAdvReq = @{
        query = '也帮我看下 6500 以内带手写笔的 iPad 平板在售推荐和验机重点'
        preferredCategory = 'pad'
        maxBudgetFen = 650000
        history = @(
            @{role='user';content=$advisorReq.query},
            @{role='assistant';content=$ad.reply}
        )
    }
    $padAdvResp = Call 'A3 buyer advisor multi-turn pad query' POST '/api/ai/advisor' $padAdvReq $buyer
    $traceIds.Add($padAdvResp.RequestId)
    $padRecs = @($padAdvResp.Data.recommendations)
    $matchedPadRec = @($padRecs | Where-Object { $_.listingId -eq $padListing.listingId })
    $padAdvOk = ($padAdvResp.Data.generationSource -eq $expectedAdvisorSource) -and ($matchedPadRec.Count -eq 1) -and (@($matchedPadRec[0].inspectionChecklist).Count -ge 2) -and (@($padAdvResp.Data.trace).Count -ge 3)
    Record 'A3 buyer advisor pad recommendation grounded' @{matchedPadListingId=$padListing.listingId;source=$expectedAdvisorSource} @{matchedCount=$matchedPadRec.Count;source=$padAdvResp.Data.generationSource;valueVerdict=if ($matchedPadRec.Count -gt 0) {$matchedPadRec[0].valueVerdict} else {''};checklistCount=if ($matchedPadRec.Count -gt 0) {@($matchedPadRec[0].inspectionChecklist).Count} else {0}} $padAdvOk $padAdvResp.RequestId

    # 4. Stop ai container -> verify advisor 503 AI_UNAVAILABLE, trade audit & full browse/detail/order unaffected -> start ai & verify healthy
    if ($WithCompose) {
        try {
            $null = Compose @('stop','ai')
            $advDown = Call 'A4 advisor returns 503 when ai stopped' POST '/api/ai/advisor' $advisorReq $buyer '' 503
            $downOk = $advDown.Data.code -eq 'AI_UNAVAILABLE' -and (-not [string]::IsNullOrWhiteSpace($advDown.Data.message))
            Record 'A4 advisor 503 AI_UNAVAILABLE payload' @{code='AI_UNAVAILABLE'} $advDown.Data $downOk $advDown.RequestId

            # Trade fallback audit works without ai (PASS + WARN)
            $tradeAuditPass = Call 'A4 trade direct audit PASS without ai' POST '/api/trade/drafts/audit' $passAuditReq $seller
            $tap = $tradeAuditPass.Data
            Record 'A4 trade direct audit PASS verified' @{passed=$true;source='RULES';reason='AI_UNAVAILABLE'} @{passed=$tap.passed;source=$tap.generationSource;reason=$tap.reason;traceCount=@($tap.trace).Count} ($tap.passed -eq $true -and $tap.generationSource -eq 'RULES' -and $tap.reason -eq 'AI_UNAVAILABLE' -and @($tap.trace).Count -ge 2) $tradeAuditPass.RequestId

            $tradeAuditWarn = Call 'A4 trade direct audit WARN without ai' POST '/api/trade/drafts/audit' $warnAuditReq $seller
            $taw = $tradeAuditWarn.Data
            Record 'A4 trade direct audit WARN verified' @{passed=$false;source='RULES';reason='AI_UNAVAILABLE'} @{passed=$taw.passed;source=$taw.generationSource;reason=$taw.reason;warnCount=@($taw.items | Where-Object {$_.level -eq 'WARN'}).Count} ($taw.passed -eq $false -and $taw.generationSource -eq 'RULES' -and $taw.reason -eq 'AI_UNAVAILABLE') $tradeAuditWarn.RequestId

            # Trade direct multi-tool quote works without ai
            $tradeQuote = Call 'A4 trade direct quote without ai' POST '/api/trade/quotes' $phone $seller
            $tq = $tradeQuote.Data
            Record 'A4 trade direct quote keeps strategy/factors/marketComp without ai' @{source='STATISTICS';reason='AI_UNAVAILABLE';medianFen=420000} @{source=$tq.generationSource;reason=$tq.reason;medianFen=$tq.quote.medianFen;strategy=$tq.strategy;activeCount=$tq.marketComp.activeCount;traceCount=@($tq.trace).Count} ($tq.generationSource -eq 'STATISTICS' -and $tq.reason -eq 'AI_UNAVAILABLE' -and $tq.strategy.balancedFen -eq 420000 -and $tq.marketComp.activeCount -ge 1 -and @($tq.trace).Count -ge 3) $tradeQuote.RequestId

            # Traditional browse, detail, order, complete completely unaffected while ai is stopped
            $browse = Call 'A4 browse listings without ai' GET "/api/trade/listings?category=phone&keyword=$suffix"
            $browseFound = @($browse.Data.items | Where-Object { $_.listingId -eq $phoneListing.listingId }).Count -eq 1
            Record 'A4 browse finds active phone listing without ai' @{found=$true} @{found=$browseFound;count=@($browse.Data.items).Count} $browseFound $browse.RequestId

            $detail = Call 'A4 listing detail without ai' GET "/api/trade/listings/$($phoneListing.listingId)"
            Record 'A4 detail shows ON_SALE without ai' @{status='ON_SALE';priceFen=388000} @{status=$detail.Data.status;priceFen=$detail.Data.priceFen} ($detail.Data.status -eq 'ON_SALE' -and $detail.Data.priceFen -eq 388000) $detail.RequestId

            $order = (Call 'A4 place order without ai' POST '/api/trade/orders' @{listingId=$phoneListing.listingId} $buyer "agent-ai-off-$suffix" 201).Data
            $completed = Call 'A4 complete order without ai' POST "/api/trade/orders/$($order.orderId)/complete" $null $buyer
            Record 'A4 order completed without ai' @{status='COMPLETED';priceFen=388000} @{status=$completed.Data.status;priceFen=$completed.Data.priceFen} ($completed.Data.status -eq 'COMPLETED' -and $completed.Data.priceFen -eq 388000) $completed.RequestId
        } finally {
            $recTimer = [Diagnostics.Stopwatch]::StartNew()
            $null = Compose @('start','ai')
            Wait-Public ai
            Wait-AiHealthy
            $recTimer.Stop()
            $summary.aiRecoveryMs = $recTimer.ElapsedMilliseconds
        }

        # Verify advisor recovers cleanly after ai restarts (and sold phone listing is no longer recommended)
        $advAfter = Call 'A4 buyer advisor recovered after ai start' POST '/api/ai/advisor' $padAdvReq $buyer
        $traceIds.Add($advAfter.RequestId)
        Record 'A4 recovered advisor returns valid recommendations' @{source=$expectedAdvisorSource;minRecs=1} @{source=$advAfter.Data.generationSource;recCount=@($advAfter.Data.recommendations).Count} ($advAfter.Data.generationSource -eq $expectedAdvisorSource -and @($advAfter.Data.recommendations).Count -ge 1) $advAfter.RequestId

        # Correlate X-Request-Id in ai & trade container logs
        $logs = Compose @('logs','--no-color','--tail','800','ai','trade')
        $matchedLines = @($logs | Where-Object { $line = $_; @($traceIds | Where-Object { $line.Contains($_) }).Count -gt 0 })
        $traceLogPath = Join-Path $projectRoot "docs/evidence/local/$EvidenceName-request-trace.log"
        $matchedLines | Set-Content -LiteralPath $traceLogPath -Encoding utf8

        $advReqId = $advResp.RequestId
        $advAiLog = @($matchedLines | Where-Object { $_.Contains($advReqId) -and $_.Contains('event=ai_result') -and $_.Contains('operation=advisor') })
        $advTradeLog = @($matchedLines | Where-Object { $_.Contains($advReqId) -and ($_.Contains('trade') -or $_.Contains('requestId=' + $advReqId)) })
        Record 'A5 advisor X-Request-Id correlates in ai container log' @{requestId=$advReqId;event='ai_result operation=advisor'} @{matchedAiLines=$advAiLog.Count;totalMatchedLines=$advTradeLog.Count} ($advAiLog.Count -ge 1) $advReqId

        $quoteReqId = $quoteResp.RequestId
        $quoteAiLog = @($matchedLines | Where-Object { $_.Contains($quoteReqId) -and $_.Contains('event=ai_result') -and $_.Contains('operation=quote') })
        Record 'A5 multi-tool quote X-Request-Id correlates in ai container log' @{requestId=$quoteReqId;event='ai_result operation=quote'} @{matchedAiLines=$quoteAiLog.Count} ($quoteAiLog.Count -ge 1) $quoteReqId

        $auditReqId = $passAudit.RequestId
        $auditAiLog = @($matchedLines | Where-Object { $_.Contains($auditReqId) -and $_.Contains('event=ai_result') -and $_.Contains('operation=audit') })
        Record 'A5 compliance audit X-Request-Id correlates in ai container log' @{requestId=$auditReqId;event='ai_result operation=audit'} @{matchedAiLines=$auditAiLog.Count} ($auditAiLog.Count -ge 1) $auditReqId
    }

    $summary.sellerDraftStyles = @('objective','sincere','concise')
    $summary.auditPassRequestId = $passAudit.RequestId
    $summary.auditWarnRequestId = $warnAudit.RequestId
    $summary.quoteRequestId = $quoteResp.RequestId
    $summary.advisorPhoneRequestId = $advResp.RequestId
    $summary.advisorPadRequestId = $padAdvResp.RequestId
    $summary.publishedListingIds = @($phoneListing.listingId, $laptopListing.listingId, $padListing.listingId)
} catch {
    $failure = $_.Exception.Message
    throw
} finally {
    $script:sharedHttp.Dispose()
    Save-Evidence
    Pop-Location
}
Write-Host "PASS $($checks.Count) new AI Agent & isolation checks. Redacted evidence: $evidencePath"
