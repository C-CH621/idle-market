param(
    [Parameter(Mandatory)][ValidateSet('Setup','PhonePublish','PhoneOrder','PhoneComplete','LaptopPublish','LaptopOrder','LaptopCancel','LaptopBuyB','LaptopCompleteB','Verify')][string]$Step,
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [ValidatePattern('^[a-z0-9_]{3,24}$')][string]$DemoPrefix = 'stage3',
    [Security.SecureString]$Password
)
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
. "$PSScriptRoot/stage3-http.ps1"
$statePath = Join-Path $projectRoot ".local/run/stage3-demo-$DemoPrefix.json"
New-Item -ItemType Directory -Force -Path (Split-Path $statePath -Parent) | Out-Null
$state = if (Test-Path -LiteralPath $statePath) { Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json -AsHashtable } else { @{} }
if ($Step -eq 'Setup') {
    if (-not $Password) { $Password = Read-Host '为三个本机演示账号设置同一个专用密码（至少 10 字符，请勿使用真实密码）' -AsSecureString }
    $plainPassword = [Net.NetworkCredential]::new('', $Password).Password
    try {
        foreach ($role in @('seller','buyera','buyerb')) { $state[$role] = Connect-MarketAccount "${DemoPrefix}_$role" $plainPassword }
    } finally { $plainPassword = $null }
    $state.baseUrl = $BaseUrl.TrimEnd('/'); $state.expiresAt = [DateTimeOffset]::UtcNow.AddSeconds($state.seller.expiresIn).ToString('o')
    Write-Host "三个账号已准备：${DemoPrefix}_seller / ${DemoPrefix}_buyera / ${DemoPrefix}_buyerb。密码仅由你掌握，令牌保存在忽略的 .local/run 中。"
} else {
    if (-not $state.seller -or [DateTimeOffset]::Parse($state.expiresAt) -le [DateTimeOffset]::UtcNow) { throw '请先执行 -Step Setup（令牌过期也可重新 Setup；保留已记录的商品与订单）。' }
    if ($state.baseUrl -ne $BaseUrl.TrimEnd('/')) { throw 'BaseUrl 与 Setup 不一致，请重新 Setup。' }
    switch ($Step) {
        'PhonePublish' {
            $body = New-MarketListingBody phone "阶段3演示手机 $(Get-Date -Format HHmmss)" 180000
            $state.phone = (Invoke-MarketApi POST '/api/trade/listings' $body $state.seller.accessToken '' 201).Data
            $state.phoneKey = [guid]::NewGuid().ToString(); [void]$state.Remove('phoneOrder')
        }
        'PhoneOrder' {
            if (-not $state.phone) { throw '先执行 PhonePublish' }
            $expectedStatus = if ($state.phoneOrder) { 200 } else { 201 }
            $state.phoneOrder = (Invoke-MarketApi POST '/api/trade/orders' @{listingId=$state.phone.listingId} $state.buyera.accessToken $state.phoneKey $expectedStatus).Data
        }
        'PhoneComplete' {
            if (-not $state.phoneOrder) { throw '先执行 PhoneOrder' }
            $state.phoneOrder = (Invoke-MarketApi POST "/api/trade/orders/$($state.phoneOrder.orderId)/complete" $null $state.buyera.accessToken).Data
        }
        'LaptopPublish' {
            $body = New-MarketListingBody laptop "阶段3演示笔记本 $(Get-Date -Format HHmmss)" 320000
            $state.laptop = (Invoke-MarketApi POST '/api/trade/listings' $body $state.seller.accessToken '' 201).Data
            $state.laptopKeyA = [guid]::NewGuid().ToString(); $state.laptopKeyB = [guid]::NewGuid().ToString(); [void]$state.Remove('laptopOrderA'); [void]$state.Remove('laptopOrderB')
        }
        'LaptopOrder' {
            if (-not $state.laptop) { throw '先执行 LaptopPublish' }
            $expectedStatus = if ($state.laptopOrderA) { 200 } else { 201 }
            $state.laptopOrderA = (Invoke-MarketApi POST '/api/trade/orders' @{listingId=$state.laptop.listingId} $state.buyera.accessToken $state.laptopKeyA $expectedStatus).Data
        }
        'LaptopCancel' {
            if (-not $state.laptopOrderA) { throw '先执行 LaptopOrder' }
            $state.laptopOrderA = (Invoke-MarketApi POST "/api/trade/orders/$($state.laptopOrderA.orderId)/cancel" $null $state.buyera.accessToken).Data
        }
        'LaptopBuyB' {
            if (-not $state.laptopOrderA -or $state.laptopOrderA.status -ne 'CANCELLED') { throw '先执行 LaptopCancel' }
            $expectedStatus = if ($state.laptopOrderB) { 200 } else { 201 }
            $state.laptopOrderB = (Invoke-MarketApi POST '/api/trade/orders' @{listingId=$state.laptop.listingId} $state.buyerb.accessToken $state.laptopKeyB $expectedStatus).Data
        }
        'LaptopCompleteB' {
            if (-not $state.laptopOrderB) { throw '先执行 LaptopBuyB' }
            $state.laptopOrderB = (Invoke-MarketApi POST "/api/trade/orders/$($state.laptopOrderB.orderId)/complete" $null $state.buyerb.accessToken).Data
        }
    }
}
$state | ConvertTo-Json -Depth 30 | Set-Content -LiteralPath $statePath -Encoding utf8
# Only IDs and business states are displayed or saved as evidence; never accessToken or password.
$summary = [ordered]@{step=$Step;timestamp=[DateTimeOffset]::Now.ToString('o');accounts=@{seller=$state.seller.user.username;buyerA=$state.buyera.user.username;buyerB=$state.buyerb.user.username}}
foreach ($entry in @(@{Name='phone';OrderA='phoneOrder'},@{Name='laptop';OrderA='laptopOrderA'})) {
    if ($state[$entry.Name]) {
        $listing = (Invoke-MarketApi GET "/api/trade/listings/$($state[$entry.Name].listingId)").Data
        $summary[$entry.Name] = @{listingId=$listing.listingId;status=$listing.status;title=$listing.title;priceFen=$listing.priceFen}
        if ($state[$entry.OrderA]) { $summary[$entry.Name].orderA = @{orderId=$state[$entry.OrderA].orderId;status=$state[$entry.OrderA].status} }
        if ($entry.Name -eq 'laptop' -and $state.laptopOrderB) { $summary.laptop.orderB = @{orderId=$state.laptopOrderB.orderId;status=$state.laptopOrderB.status} }
    }
}
$evidencePath = Join-Path $projectRoot "docs/evidence/local/stage3-demo-$DemoPrefix-$Step.json"
if ($Step -eq 'Verify') {
    if ($summary.phone.status -ne 'SOLD' -or $summary.phone.orderA.status -ne 'COMPLETED' -or
        $summary.laptop.status -notin @('LOCKED','SOLD') -or $summary.laptop.orderA.status -ne 'CANCELLED' -or
        -not $summary.laptop.orderB.orderId -or $summary.laptop.orderA.orderId -eq $summary.laptop.orderB.orderId) { throw '两条演示流程尚未完成，请核对上面的步骤与 ID。' }
}
$summary | ConvertTo-Json -Depth 15 | Tee-Object -FilePath $evidencePath
Write-Host "脱敏状态记录：$evidencePath。请人工完成浏览器截图，避免记录 Authorization、令牌或密码。"
