# Helpers shared by automatic acceptance and the step-by-step manual demo. PowerShell 7+.
function Invoke-MarketApi {
    param([string]$Method, [string]$Path, $Body = $null, [string]$Token = '', [string]$Key = '', [int]$Expected = 200)
    $requestArgs = @{Uri=$BaseUrl.TrimEnd('/')+$Path;Method=$Method;TimeoutSec=20;SkipHttpErrorCheck=$true;Headers=@{}}
    if ($Token) { $requestArgs.Headers.Authorization = "Bearer $Token" }
    if ($Key) { $requestArgs.Headers.'Idempotency-Key' = $Key }
    if ($null -ne $Body) { $requestArgs.ContentType='application/json; charset=utf-8'; $requestArgs.Body=[Text.Encoding]::UTF8.GetBytes(($Body | ConvertTo-Json -Depth 30 -Compress)) }
    $response = Invoke-WebRequest @requestArgs
    $data = $response.Content | ConvertFrom-Json -AsHashtable
    if ([int]$response.StatusCode -ne $Expected) { throw "$Method $Path expected HTTP $Expected, got $([int]$response.StatusCode): $($response.Content)" }
    return @{Status=[int]$response.StatusCode;Data=$data}
}
function New-MarketListingBody {
    param([string]$Category, [string]$Title, [long]$PriceFen)
    $catalog = (Invoke-MarketApi GET "/api/trade/catalog?category=$Category").Data
    $sku = $catalog.skus[0]; $selections = [ordered]@{}
    foreach ($field in $catalog.fields) {
        $selections[$field.id] = @($(if ($field.kind -eq 'configuration') { $sku.configuration[$field.id] } else { $field.options[0].id }))
    }
    return @{category=$Category;catalogVersion=$catalog.version;skuId=$sku.id;selections=$selections;title=$Title;description='本机课程演示商品；状态如实填写，线下当面交付。';priceFen=$PriceFen}
}
function Connect-MarketAccount {
    param([string]$Username, [string]$Password)
    $body = @{username=$Username;password=$Password}
    try { $null = Invoke-MarketApi POST '/api/auth/register' $body '' '' 201 }
    catch { if ($_.Exception.Message -notmatch 'HTTP 201, got 409:') { throw } }
    return (Invoke-MarketApi POST '/api/auth/login' $body).Data
}
