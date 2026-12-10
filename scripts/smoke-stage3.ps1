param([string]$BaseUrl = 'http://127.0.0.1:8080')
$ErrorActionPreference = 'Stop'
. "$PSScriptRoot/env.ps1"
. "$PSScriptRoot/runtime-env.ps1"
. "$PSScriptRoot/stage3-http.ps1"
$checks = [Collections.Generic.List[object]]::new()
function Check([string]$Name, [string]$Method, [string]$Path, $Body=$null, [string]$Token='', [string]$Key='', [int]$Expected=200) {
    $response = Invoke-MarketApi $Method $Path $Body $Token $Key $Expected
    $checks.Add(@{scenario=$Name;expected=$Expected;actual=$response.Status;passed=$true})
    Write-Host "PASS $Name HTTP $($response.Status)"
    return $response.Data
}
$suffix = [guid]::NewGuid().ToString('N').Substring(0,12)
$demoPassword = 'Local-only-' + [guid]::NewGuid().ToString('N')
$accounts = @{}
foreach ($role in @('seller','buyera','buyerb')) {
    $body = @{username="s3_${suffix}_$role";password=$demoPassword}
    $null = Check "$role registration" POST '/api/auth/register' $body '' '' 201
    $accounts[$role] = Check "$role login" POST '/api/auth/login' $body
}
$demoPassword = $null
$seller = $accounts.seller.accessToken; $buyerA = $accounts.buyera.accessToken; $buyerB = $accounts.buyerb.accessToken
$null = Check 'trade requires login' GET '/api/trade/orders' $null '' '' 401
$null = Check 'ai requires login' GET '/api/ai/session' $null '' '' 401
$null = Check 'valid account accepted by ai' GET '/api/ai/session' $null $buyerA
$null = Check 'current account identity' GET '/api/auth/me' $null $buyerA
# Modify signed payload without its signature; both resource services must reject it.
$segments = $buyerA.Split('.')
$segments[1] = $segments[1].Substring(0,$segments[1].Length-1) + $(if ($segments[1].EndsWith('A')) {'B'} else {'A'})
$tampered = $segments -join '.'
$null = Check 'trade rejects tampered JWT' GET '/api/trade/orders' $null $tampered '' 401
$null = Check 'ai rejects tampered JWT' GET '/api/ai/session' $null $tampered '' 401

# Mint boundary fixtures with the local-only signing secret; no secret/token is printed or included in evidence.
function Base64Url([byte[]]$Bytes) { return [Convert]::ToBase64String($Bytes).TrimEnd('=').Replace('+','-').Replace('/','_') }
function New-BoundaryToken([string]$Subject, [string]$Username, [long]$ExpiresAt) {
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $header = Base64Url ([Text.Encoding]::UTF8.GetBytes('{"alg":"HS256","typ":"JWT"}'))
    $claims = @{iss='idle-market';aud=@('idle-services');sub=$Subject;username=$Username;iat=$now-120;exp=$ExpiresAt} | ConvertTo-Json -Compress
    $payload = Base64Url ([Text.Encoding]::UTF8.GetBytes($claims)); $unsigned = "$header.$payload"
    $hmac = [Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($env:JWT_SECRET))
    try { return "$unsigned.$(Base64Url ($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($unsigned))))" } finally { $hmac.Dispose() }
}
$now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$expired = New-BoundaryToken $accounts.buyera.user.id $accounts.buyera.user.username ($now-30)
$unknown = New-BoundaryToken ([guid]::NewGuid().ToString()) 'missing_local_account' ($now+600)
$mismatch = New-BoundaryToken $accounts.buyera.user.id 'different_local_account' ($now+600)
foreach ($target in @(@{Name='trade';Path='/api/trade/orders'},@{Name='ai';Path='/api/ai/session'})) {
    $null = Check "$($target.Name) rejects expired JWT" GET $target.Path $null $expired '' 401
    $null = Check "$($target.Name) rejects nonexistent account" GET $target.Path $null $unknown '' 401
    $null = Check "$($target.Name) rejects identity mismatch" GET $target.Path $null $mismatch '' 401
}

$phoneBody = New-MarketListingBody phone "实测手机_$suffix" 180000
$phone = Check 'seller publishes phone' POST '/api/trade/listings' $phoneBody $seller '' 201
$laptopBody = New-MarketListingBody laptop "实测笔记本_$suffix" 320000
$laptop = Check 'seller publishes laptop' POST '/api/trade/listings' $laptopBody $seller '' 201
$found = Check 'search by category and keyword' GET "/api/trade/listings?category=phone&keyword=$suffix"
if ($found.items.Count -ne 1 -or $found.items[0].listingId -ne $phone.listingId) { throw 'Search result does not match published phone' }
$detail = Check 'listing contains stored option snapshots' GET "/api/trade/listings/$($phone.listingId)"
if ($detail.optionLabels.'phone.brand'.options[0].label -ne 'Apple' -or $detail.priceFen -ne 180000 -or $detail.sellerId -ne $accounts.seller.user.id) { throw 'Listing snapshot, price or seller mismatch' }
$null = Check 'seller cannot purchase own listing' POST '/api/trade/orders' @{listingId=$phone.listingId} $seller 'self' 403
$phoneOrder = Check 'first order returns 201' POST '/api/trade/orders' @{listingId=$phone.listingId} $buyerA 'phone-a' 201
$replay = Check 'same key replay returns 200' POST '/api/trade/orders' @{listingId=$phone.listingId} $buyerA 'phone-a'
if ($replay.orderId -ne $phoneOrder.orderId) { throw 'Replay must return original orderId' }
$null = Check 'same key different listing conflicts' POST '/api/trade/orders' @{listingId=$laptop.listingId} $buyerA 'phone-a' 409
$null = Check 'another buyer cannot purchase locked listing' POST '/api/trade/orders' @{listingId=$phone.listingId} $buyerB 'phone-b' 409
$null = Check 'unrelated buyer cannot complete' POST "/api/trade/orders/$($phoneOrder.orderId)/complete" $null $buyerB '' 403
$completed = Check 'buyer A confirms phone transaction' POST "/api/trade/orders/$($phoneOrder.orderId)/complete" $null $buyerA
if ($completed.status -ne 'COMPLETED') { throw 'Expected completed order' }
$null = Check 'completed order cannot complete again' POST "/api/trade/orders/$($phoneOrder.orderId)/complete" $null $buyerA '' 409
$null = Check 'completed order cannot cancel' POST "/api/trade/orders/$($phoneOrder.orderId)/cancel" $null $buyerA '' 409
$null = Check 'completed order replay still returns 200' POST '/api/trade/orders' @{listingId=$phone.listingId} $buyerA 'phone-a'
$phoneState = Check 'completed phone is sold' GET "/api/trade/listings/$($phone.listingId)"
if ($phoneState.status -ne 'SOLD') { throw 'Phone must be SOLD' }

$laptopOrderA = Check 'buyer A orders laptop' POST '/api/trade/orders' @{listingId=$laptop.listingId} $buyerA 'laptop-a' 201
$cancelled = Check 'buyer A cancels laptop order' POST "/api/trade/orders/$($laptopOrderA.orderId)/cancel" $null $buyerA
if ($cancelled.status -ne 'CANCELLED') { throw 'Expected cancelled order' }
$released = Check 'cancelled laptop returns on sale' GET "/api/trade/listings/$($laptop.listingId)"
if ($released.status -ne 'ON_SALE') { throw 'Laptop must be ON_SALE' }
$laptopOrderB = Check 'buyer B purchases released laptop' POST '/api/trade/orders' @{listingId=$laptop.listingId} $buyerB 'laptop-b' 201
if ($laptopOrderA.orderId -eq $laptopOrderB.orderId) { throw 'Repurchase must create a new orderId' }
$oldReplay = Check 'old cancelled key replays history' POST '/api/trade/orders' @{listingId=$laptop.listingId} $buyerA 'laptop-a'
if ($oldReplay.status -ne 'CANCELLED' -or $oldReplay.orderId -ne $laptopOrderA.orderId) { throw 'Historical replay mismatch' }
$null = Check 'old order cannot release new lock' POST "/api/trade/orders/$($laptopOrderA.orderId)/cancel" $null $buyerA '' 409
$mine = Check 'seller sees sale history' GET '/api/trade/orders' $null $seller
if (@($mine.items | Where-Object { $_.listingId -eq $laptop.listingId }).Count -ne 2) { throw 'Cancelled history and new laptop order must both exist' }
$buyerOrders = Check 'buyer A sees only own purchases' GET '/api/trade/orders' $null $buyerA
if ($buyerOrders.items.Count -ne 2 -or @($buyerOrders.items | Where-Object { $_.buyerId -ne $accounts.buyera.user.id }).Count -ne 0) { throw 'My orders leaked another account' }
$finalLaptop = Check 'laptop now locked for buyer B' GET "/api/trade/listings/$($laptop.listingId)"
if ($finalLaptop.status -ne 'LOCKED') { throw 'Laptop must be LOCKED' }
$report = @{timestamp=[DateTimeOffset]::Now.ToString('o');checks=$checks;phone=@{listingId=$phone.listingId;orderId=$phoneOrder.orderId;status=$phoneState.status};laptop=@{listingId=$laptop.listingId;cancelledOrderId=$laptopOrderA.orderId;newOrderId=$laptopOrderB.orderId;status=$finalLaptop.status};credentials='omitted';screenshots='manual only'}
$report | ConvertTo-Json -Depth 15 | Set-Content -LiteralPath (Join-Path $projectRoot 'docs/evidence/local/smoke-stage3.json') -Encoding utf8
Write-Host "All $($checks.Count) stage 3 HTTP checks passed. No passwords or tokens were saved in evidence."
