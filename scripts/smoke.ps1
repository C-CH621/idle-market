param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [ValidateSet('Template','Online')][string]$Mode = 'Template',
    [switch]$WithCompose,
    [ValidateRange(1,20)][int]$ConcurrencyRounds = 3,
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9._-]*$')][string]$EvidenceName = 'stage7-smoke'
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
. "$PSScriptRoot/env.ps1"
if ($WithCompose) { . "$PSScriptRoot/compose-env.ps1" -Online:($Mode -eq 'Online') }
$BaseUrl = $BaseUrl.TrimEnd('/')
$checks = [Collections.Generic.List[object]]::new()
$ordersToKeep = [Collections.Generic.List[object]]::new()
$traceIds = [Collections.Generic.List[string]]::new()
$startedAt = [DateTimeOffset]::Now.ToString('o')
$failure = $null
$evidencePath = Join-Path $projectRoot "docs/evidence/local/$EvidenceName.json"
function Save-Evidence {
    [ordered]@{startedAt=$startedAt;finishedAt=[DateTimeOffset]::Now.ToString('o');baseUrl=$BaseUrl;mode=$Mode;
        withCompose=[bool]$WithCompose;concurrencyRounds=$ConcurrencyRounds;passed=($null -eq $failure);
        failure=$failure;checks=@($checks.ToArray());orders=@($ordersToKeep.ToArray())} |
        ConvertTo-Json -Depth 35 | Set-Content -LiteralPath $evidencePath -Encoding utf8
}
function Record([string]$Name, $Expected, $Actual, [bool]$Passed, [string]$RequestId = '') {
    if (-not $RequestId) { $RequestId=$script:lastRequestId }
    $checks.Add([ordered]@{name=$Name;requestId=$RequestId;expected=$Expected;actual=$Actual;passed=$Passed})
    $expectedText = ConvertTo-Json -InputObject $Expected -Depth 10 -Compress
    $actualText = ConvertTo-Json -InputObject $Actual -Depth 10 -Compress
    Write-Host "$(if ($Passed) {'PASS'} else {'FAIL'}) $Name requestId=$RequestId expected=$expectedText actual=$actualText"
    if (-not $Passed) { throw "Check failed: $Name (see redacted evidence)" }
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
    if ($null -eq $Text -or $Text.Trim().Length -eq 0) { return $null }
    if ($PSVersionTable.PSVersion.Major -ge 6) { return $Text | ConvertFrom-Json -AsHashtable }
    return Convert-ToHashtable ($Text | ConvertFrom-Json)
}
$script:sharedHttp = [Net.Http.HttpClient]::new()
$script:sharedHttp.Timeout = [TimeSpan]::FromSeconds(35)
function Call([string]$Name, [string]$Method, [string]$Path, $Body=$null, [string]$Token='', [string]$Key='', [int]$Expected=200) {
    $id = [guid]::NewGuid().ToString()
    $script:lastRequestId=$id
    $req = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), ($BaseUrl+$Path))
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
    $matched = $receivedId -eq $id -and ($null -eq $data -or -not $data.requestId -or $data.requestId -eq $id)
    $code = if ($data -is [Collections.IDictionary]) { $data['code'] } else { $null }
    Record $Name @{status=$Expected;traceMatches=$true} @{status=$status;traceMatches=$matched;elapsedMs=$timer.ElapsedMilliseconds;code=$code} ($status -eq $Expected -and $matched) $id
    return @{Data=$data;Status=$status;RequestId=$id;ElapsedMs=$timer.ElapsedMilliseconds}
}
function Clone($Object) { return Parse-Json ($Object | ConvertTo-Json -Depth 30) }
function Selection([string]$Category) {
    $catalog = (Call "catalog $Category" GET "/api/trade/catalog?category=$Category").Data
    $sku = $catalog.skus[0]; $selections = [ordered]@{}
    foreach ($field in $catalog.fields) { $selections[$field.id] = @($(if ($field.kind -eq 'configuration') { $sku.configuration[$field.id] } else { $field.options[0].id })) }
    if ($Category -eq 'phone') {
        $selections['phone.repair']=@('phone.repair.unknown'); $selections['phone.defects']=@('phone.defects.frame_dent'); $selections['phone.accessories']=@('phone.accessories.cable')
    } elseif ($Category -eq 'pad') {
        $selections['pad.repair']=@('pad.repair.unknown'); $selections['pad.accessories']=@('pad.accessories.stylus')
    } else { $selections['laptop.keyboard']=@('laptop.keyboard.unknown') }
    return @{category=$Category;catalogVersion=$catalog.version;skuId=$sku.id;selections=$selections}
}
function Publish([string]$Name, $Selection, [string]$Token, [long]$Price=173800, $Draft=$null) {
    $body = Clone $Selection
    $body.title = "$Name $suffix"; $body.description = '本机架构回归商品，如实填写，线下当面交付。'
    if ($Draft) { $body.title="$($Draft.title) $suffix"; $body.description=$Draft.description }
    $body.priceFen = $Price
    return (Call $Name POST '/api/trade/listings' $body $Token '' 201).Data
}
function Keep-Order($Order) {
    $ordersToKeep.Add(@{orderId=$Order.orderId;listingId=$Order.listingId;status=$Order.status;priceFen=$Order.priceFen})
}
function Quote-Check([string]$Name, $Response, [string]$Category) {
    $q = $Response.Data.quote
    $median = switch ($Category) { 'phone' {420000} 'pad' {640000} default {700000} }
    $q25 = switch ($Category) { 'phone' {410000} 'pad' {630000} default {680000} }
    $q75 = switch ($Category) { 'phone' {430000} 'pad' {650000} default {720000} }
    $expected = @{count=5;medianFen=$median;q25Fen=$q25;q75Fen=$q75;sampleVersion='2026.12.06-v1';asOf='2026-12-06';source='SIMULATED'}
    $actual = @{}; $ok = $true
    foreach ($key in $expected.Keys) { $actual[$key]=$q[$key]; $ok=$ok -and $q[$key] -eq $expected[$key] }
    $ok = $ok -and $Response.Data.label.Contains('近期行情') -and $Response.Data.explanation.Contains('中位价')
    Record $Name $expected $actual $ok $Response.RequestId
}
function Compose([string[]]$Arguments) {
    $prev = $ErrorActionPreference; $ErrorActionPreference = 'Continue'
    try { $output = @(& docker compose @Arguments 2>&1 | ForEach-Object { "$_" }) } finally { $ErrorActionPreference = $prev }
    if ($LASTEXITCODE -ne 0) { throw "docker compose $($Arguments[0]) failed: $($output -join ' ')" }
    return $output
}
function Wait-Public([string]$Api) {
    $timer=[Diagnostics.Stopwatch]::StartNew(); $ready=$false; $id=''
    $probeClient = [Net.Http.HttpClient]::new(); $probeClient.Timeout = [TimeSpan]::FromSeconds(3)
    try {
        while ($timer.Elapsed.TotalSeconds -lt 120) {
            try {
                $id=[guid]::NewGuid().ToString()
                $req=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get, "$BaseUrl/api/$Api/health")
                $req.Headers.Add('X-Request-Id', $id)
                $r=$probeClient.SendAsync($req).GetAwaiter().GetResult()
                $txt=[Text.Encoding]::UTF8.GetString($r.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult())
                $code=[int]$r.StatusCode; $r.Dispose(); $req.Dispose()
                if ($code -eq 200 -and (Parse-Json $txt).status -eq 'UP') { $ready=$true; break }
            } catch {}
            Start-Sleep -Milliseconds 300
        }
    } finally { $probeClient.Dispose() }
    Record "$Api public readiness" 'UP within 120s' @{ready=$ready;elapsedMs=$timer.ElapsedMilliseconds} $ready $id
}
function Samples([switch]$Reload) {
    $id=[guid]::NewGuid().ToString(); $operation=if ($Reload) {'reload'} else {'snapshot'}
    $raw=(Compose @('exec','-T','trade','bash','/app/samples.sh',$operation,$id)) -join "`n"
    $body=Parse-Json ($raw -split "`n" | Where-Object { $_.StartsWith('{') } | Select-Object -Last 1)
    $ok=$raw -match '^HTTP/1\.[01] 200' -and $raw -match [regex]::Escape($id)
    Record "samples $operation" @{count=3594;source='SIMULATED'} $body ($ok -and $body.count -eq 3594 -and $body.source -eq 'SIMULATED' -and $body.sampleVersion -eq '2026.12.06-v1') $id
    return $body
}
function Verify-KeptOrders([string]$Name) {
    $all=(Call "$Name seller orders" GET '/api/trade/orders?limit=100' $null $seller).Data.items
    foreach ($expected in $ordersToKeep) {
        $actual=@($all | Where-Object orderId -EQ $expected.orderId)
        Record "$Name order persistence" $expected $actual ($actual.Count -eq 1 -and $actual[0].status -eq $expected.status -and $actual[0].priceFen -eq $expected.priceFen -and $actual[0].listingId -eq $expected.listingId)
    }
}
Push-Location $projectRoot
try {
    if ($Mode -eq 'Template' -and $WithCompose) {
        # Apply the empty-key environment before any ai request, including after an Online run.
        $null=Compose @('up','-d','--no-build','--wait','--wait-timeout','120','ai')
    }
    $suffix=[guid]::NewGuid().ToString('N').Substring(0,10)
    $accounts=@{}
    foreach ($role in @('seller','buyera','buyerb')) {
        $credentials=@{username="s67_${suffix}_$role";password=('Local-test-'+[guid]::NewGuid().ToString('N'))}
        $null=Call "$role register" POST '/api/auth/register' $credentials '' '' 201
        $accounts[$role]=(Call "$role login" POST '/api/auth/login' $credentials).Data
    }
    $credentials=$null
    $seller=$accounts.seller.accessToken; $buyerA=$accounts.buyera.accessToken; $buyerB=$accounts.buyerb.accessToken
    $phone=Selection phone; $laptop=Selection laptop; $pad=Selection pad
    foreach ($category in @('phone','laptop','pad')) {
        $selection=switch ($category) { 'phone' {$phone} 'pad' {$pad} default {$laptop} }
        $buyer=if ($category -eq 'laptop') {$buyerB} else {$buyerA}
        $directTemplate=$Mode -eq 'Template' -and -not $WithCompose
        $draftPath=if ($directTemplate) {'/api/trade/drafts/template'} else {'/api/ai/drafts'}
        $quotePath=if ($directTemplate) {'/api/trade/quotes'} else {'/api/ai/quotes'}
        $draft=Call "S1 $category draft" POST $draftPath $selection $seller
        $source=if ($Mode -eq 'Online') {'AI'} else {'TEMPLATE'}
        $ok=$draft.Data.generationSource -eq $source
        if ($Mode -eq 'Template') { $ok=$ok -and $draft.Data.reason -eq $(if ($directTemplate) {'AI_UNAVAILABLE'} else {'MODEL_NOT_CONFIGURED'}) }
        $facts=switch ($category) {
            'phone' { @('维修情况：未知','边框磕碰','数据线') }
            'pad' { @('维修情况：未知','手写笔') }
            default { @('键盘','未知') }
        }
        foreach ($fact in $facts) { $ok=$ok -and $draft.Data.description.Contains($fact) }
        Record "S1 $category draft facts" @{source=$source;facts=$facts} @{source=$draft.Data.generationSource;reason=$draft.Data.reason;description=$draft.Data.description} $ok $draft.RequestId
        $quote=Call "S1 $category quote" POST $quotePath $selection $seller
        Quote-Check "S1 $category fixed quote" $quote $category
        $traceIds.Add($quote.RequestId)
        $quoteSource=if ($Mode -eq 'Online') {'AI_TOOL'} else {'STATISTICS'}
        Record "S1 $category pricing mode" $quoteSource $quote.Data.generationSource ($quote.Data.generationSource -eq $quoteSource) $quote.RequestId
        $listing=Publish "S1 $category publish" $selection $seller $quote.Data.quote.medianFen $draft.Data
        $order=(Call "S1 $category buyer order" POST '/api/trade/orders' @{listingId=$listing.listingId} $buyer "normal-$category" 201).Data
        $complete=Call "S1 $category complete" POST "/api/trade/orders/$($order.orderId)/complete" $null $buyer
        Record "S1 $category order state" 'COMPLETED' $complete.Data.status ($complete.Data.status -eq 'COMPLETED') $complete.RequestId
        $detail=Call "S1 $category sold listing" GET "/api/trade/listings/$($listing.listingId)"
        Record "S1 $category listing state" 'SOLD' $detail.Data.status ($detail.Data.status -eq 'SOLD') $detail.RequestId
        $query=Call "S1 $category buyer query" GET '/api/trade/orders' $null $buyer
        Record "S1 $category buyer sees order" $order.orderId @($query.Data.items.orderId) ($order.orderId -in $query.Data.items.orderId) $query.RequestId
        Keep-Order $complete.Data
    }
    $cross=Clone $phone; $cross.skuId=$laptop.skuId; $cross.selections['laptop.ram']=@('laptop.ram.16')
    $bad=Call 'S2 cross-category validation' POST '/api/trade/catalog/validate' $cross '' '' 422
    Record 'S2 field errors contain choices' 'skuId error with allowedValues' $bad.Data.errors (@($bad.Data.errors | Where-Object { $_.field -eq 'skuId' -and $_.allowedValues.Count -gt 0 }).Count -eq 1) $bad.RequestId
    $invalid=Clone $laptop
    $catalog=(Call 'S2 laptop catalog' GET '/api/trade/catalog?category=laptop').Data
    $memory=@($catalog.fields | Where-Object id -EQ 'laptop.ram')[0]
    $invalid.selections['laptop.ram']=@(@($memory.options | Where-Object { $_.id -ne $laptop.selections['laptop.ram'][0] })[0].id)
    $bad=Call 'S2 illegal configuration' POST '/api/trade/catalog/validate' $invalid '' '' 422
    Record 'S2 illegal configuration field' 'laptop.ram error' $bad.Data.errors (@($bad.Data.errors | Where-Object field -EQ 'laptop.ram').Count -gt 0) $bad.RequestId
    $invalid.title='无效组合'; $invalid.description='不能发布'; $invalid.priceFen=100
    $null=Call 'S2 invalid publication rejected' POST '/api/trade/listings' $invalid $seller '' 422
    $null=Call 'S2 unauthenticated order' POST '/api/trade/orders' @{listingId=$ordersToKeep[0].listingId} '' 'unauthenticated' 401
    $listing=Publish 'S2 permission fixture' $phone $seller
    $pending=(Call 'S2 buyer A pending order' POST '/api/trade/orders' @{listingId=$listing.listingId} $buyerA 'permission' 201).Data
    $null=Call 'S2 buyer B forbidden completion' POST "/api/trade/orders/$($pending.orderId)/complete" $null $buyerB '' 403
    $after=Call 'S2 order after forbidden completion' GET '/api/trade/orders' $null $buyerA
    $state=@($after.Data.items | Where-Object orderId -EQ $pending.orderId)[0].status
    Record 'S2 forbidden completion preserves order' 'PENDING' $state ($state -eq 'PENDING') $after.RequestId
    $detail=Call 'S2 locked listing unchanged' GET "/api/trade/listings/$($listing.listingId)"
    Record 'S2 forbidden completion preserves lock' 'LOCKED' $detail.Data.status ($detail.Data.status -eq 'LOCKED') $detail.RequestId
    Keep-Order $pending
    $null=Call 'S2 internal route hidden' GET '/internal/samples' $null '' '' 404

    $client=[Net.Http.HttpClient]::new(); $client.Timeout=[TimeSpan]::FromSeconds(30)
    try {
        for ($round=1; $round -le $ConcurrencyRounds; $round++) {
            $listing=Publish "S3 round $round new race item" $phone $seller
            $other=Publish "S3 round $round separate conflict item" $laptop $seller
            $requests=@(); $tasks=@(); $participants=@()
            foreach ($participant in @(@{name='A';token=$buyerA},@{name='B';token=$buyerB})) {
                $id=[guid]::NewGuid().ToString(); $key="race-$suffix-$round-$($participant.name)"
                $request=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Post,"$BaseUrl/api/trade/orders")
                $request.Headers.Add('Authorization',"Bearer $($participant.token)"); $request.Headers.Add('Idempotency-Key',$key); $request.Headers.Add('X-Request-Id',$id)
                $request.Content=[Net.Http.StringContent]::new((@{listingId=$listing.listingId} | ConvertTo-Json -Compress),[Text.Encoding]::UTF8,'application/json')
                $participants+=@{name=$participant.name;token=$participant.token;key=$key;id=$id}; $requests+=$request
            }
            # Both HTTP operations are in flight before either is awaited.
            foreach ($request in $requests) { $tasks += $client.SendAsync($request) }
            $results=@()
            for ($i=0; $i -lt $tasks.Count; $i++) {
                $r=$tasks[$i].GetAwaiter().GetResult(); $data=Parse-Json ([Text.Encoding]::UTF8.GetString($r.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()))
                $rid=$r.Headers.GetValues('X-Request-Id') -join ','
                $results+=@{status=[int]$r.StatusCode;data=$data;participant=$participants[$i]}
                Record "S3 round $round buyer $($participants[$i].name)" '201 or 409; matching requestId' @{status=[int]$r.StatusCode;code=$data.code;orderId=$data.orderId} ([int]$r.StatusCode -in @(201,409) -and $rid -eq $participants[$i].id) $participants[$i].id
                $r.Dispose(); $requests[$i].Dispose()
            }
            $statuses=@($results.status | Sort-Object)
            Record "S3 round $round exactly one winner" @(201,409) $statuses (($statuses -join ',') -eq '201,409')
            $winner=@($results | Where-Object status -EQ 201)[0]
            $a=(Call "S3 round $round buyer A orders" GET '/api/trade/orders?limit=100' $null $buyerA).Data.items
            $b=(Call "S3 round $round buyer B orders" GET '/api/trade/orders?limit=100' $null $buyerB).Data.items
            $effective=@((@($a)+@($b)) | Where-Object { $_.listingId -eq $listing.listingId -and $_.status -in @('PENDING','COMPLETED') })
            Record "S3 round $round effective order count" 1 $effective.Count ($effective.Count -eq 1)
            $replay=Call "S3 round $round idempotent replay" POST '/api/trade/orders' @{listingId=$listing.listingId} $winner.participant.token $winner.participant.key 200
            Record "S3 round $round same original order" $winner.data.orderId $replay.Data.orderId ($replay.Data.orderId -eq $winner.data.orderId) $replay.RequestId
            $conflict=Call "S3 round $round same key other item" POST '/api/trade/orders' @{listingId=$other.listingId} $winner.participant.token $winner.participant.key 409
            Record "S3 round $round conflict code" 'IDEMPOTENCY_CONFLICT' $conflict.Data.code ($conflict.Data.code -eq 'IDEMPOTENCY_CONFLICT') $conflict.RequestId
            $untouched=Call "S3 round $round other item unchanged" GET "/api/trade/listings/$($other.listingId)"
            Record "S3 round $round other item remains available" 'ON_SALE' $untouched.Data.status ($untouched.Data.status -eq 'ON_SALE') $untouched.RequestId
            $completed=(Call "S3 round $round winner completion" POST "/api/trade/orders/$($winner.data.orderId)/complete" $null $winner.participant.token).Data
            Keep-Order $completed
        }
    } finally { $client.Dispose() }

    if ($WithCompose) {
        try {
            $null=Compose @('stop','ai')
            $unavailable=Call 'S4 stopped ai clear error' POST '/api/ai/drafts' $phone $seller '' 503
            Record 'S4 error offers manual fallback' 'AI_UNAVAILABLE and clear message' $unavailable.Data ($unavailable.Data.code -eq 'AI_UNAVAILABLE' -and $unavailable.Data.message.Contains('手动')) $unavailable.RequestId
            $draft=Call 'S4 trade template without ai' POST '/api/trade/drafts/template' $phone $seller
            $quote=Call 'S4 direct statistics without ai' POST '/api/trade/quotes' $phone $seller
            Quote-Check 'S4 quote unchanged without ai' $quote phone
            $listing=Publish 'S4 manual publish without ai' $phone $seller 423800 $draft.Data
            $order=(Call 'S4 manual order without ai' POST '/api/trade/orders' @{listingId=$listing.listingId} $buyerA 'ai-off' 201).Data
            $completed=Call 'S4 manual completion without ai' POST "/api/trade/orders/$($order.orderId)/complete" $null $buyerA
            Record 'S4 manual transaction succeeds' @{status='COMPLETED';priceFen=423800} @{status=$completed.Data.status;priceFen=$completed.Data.priceFen} ($completed.Data.status -eq 'COMPLETED' -and $completed.Data.priceFen -eq 423800) $completed.RequestId
            Keep-Order $completed.Data
        } finally {
            $recovery=[Diagnostics.Stopwatch]::StartNew(); $null=Compose @('start','ai'); Wait-Public ai
            Record 'S4 ai restart recovery' '<120000ms' $recovery.ElapsedMilliseconds ($recovery.ElapsedMilliseconds -lt 120000)
        }
        $restored=Call 'S4 restored ai draft' POST '/api/ai/drafts' $phone $seller
        $expectedSource=if ($Mode -eq 'Online') {'AI'} else {'TEMPLATE'}
        Record 'S4 restored ai mode' $expectedSource $restored.Data.generationSource ($restored.Data.generationSource -eq $expectedSource) $restored.RequestId
        $traceIds.Add($restored.RequestId)
        Verify-KeptOrders 'S5 before restart'
        $catalogBefore=(Call 'S5 dictionary before restart' GET '/api/trade/catalog?category=phone').Data.version
        $before=Samples; $reload1=Samples -Reload; $reload2=Samples -Reload
        Record 'S5 duplicate imports stable' $before @($reload1,$reload2) (($before | ConvertTo-Json -Compress) -eq ($reload1 | ConvertTo-Json -Compress) -and ($before | ConvertTo-Json -Compress) -eq ($reload2 | ConvertTo-Json -Compress))
        $null=Compose @('exec','-T','db','bash','/project-db/init.sh')
        $timer=[Diagnostics.Stopwatch]::StartNew(); $null=Compose @('restart','db','trade')
        Wait-Public auth; Wait-Public trade
        Verify-KeptOrders 'S5 after restart'
        $after=Samples
        $catalogAfter=Call 'S5 dictionary after restart' GET '/api/trade/catalog?category=phone'
        Record 'S5 dictionary version persists' $catalogBefore $catalogAfter.Data.version ($catalogBefore -eq $catalogAfter.Data.version) $catalogAfter.RequestId
        Record 'S5 samples survive restart' $before $after (($before | ConvertTo-Json -Compress) -eq ($after | ConvertTo-Json -Compress))
        $quote=Call 'S5 fixed quote after restart' POST '/api/trade/quotes' $phone $seller
        Quote-Check 'S5 restored fixed quote' $quote phone
        Record 'S5 db and trade recovery' '<120000ms including data verification' $timer.ElapsedMilliseconds ($timer.ElapsedMilliseconds -lt 120000)
        $logs=Compose @('logs','--no-color','--tail','600','ai','trade')
        $trace=@($logs | Where-Object { $line=$_; @($traceIds | Where-Object { $line.Contains($_) }).Count -gt 0 })
        $trace | Set-Content -LiteralPath (Join-Path $projectRoot "docs/evidence/local/$EvidenceName-request-trace.log") -Encoding utf8
        foreach ($id in $traceIds) { Record 'S4 correlated request log' $id 'found in ai/trade logs' (@($trace | Where-Object { $_.Contains($id) -and $_.Contains('event=ai_result') }).Count -gt 0) $id }
    }
    Verify-KeptOrders 'final'
} catch { $failure=$_.Exception.Message; throw }
finally { $script:sharedHttp.Dispose(); Save-Evidence; Pop-Location }
Write-Host "PASS $($checks.Count) checks. Redacted evidence: $evidencePath"

