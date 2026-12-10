param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [switch]$CleanTestData,
    [switch]$SeedListings,
    [switch]$VerifyAudit
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
try {
    $utf8NoBom = [Text.UTF8Encoding]::new($false)
    [Console]::InputEncoding = $utf8NoBom
    [Console]::OutputEncoding = $utf8NoBom
    $OutputEncoding = $utf8NoBom
} catch {}

. "$PSScriptRoot/env.ps1"
if (-not $CleanTestData -and -not $SeedListings) {
    Write-Host '用法: ./scripts/seed-market.ps1 [-BaseUrl http://127.0.0.1:8080] [-CleanTestData] [-SeedListings] [-VerifyAudit]'
    Write-Host '示例: ./scripts/seed-market.ps1 -CleanTestData -SeedListings'
    exit 0
}

$BaseUrl = $BaseUrl.TrimEnd('/')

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

function Invoke-Api([Net.Http.HttpClient]$Client, [string]$Method, [string]$Path, $Body = $null, [string]$Token = '') {
    $req = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), ($BaseUrl + $Path))
    $req.Headers.Add('X-Request-Id', [guid]::NewGuid().ToString())
    if ($Token) { $req.Headers.Add('Authorization', "Bearer $Token") }
    if ($null -ne $Body) {
        $jsonBody = $Body | ConvertTo-Json -Depth 30 -Compress
        $req.Content = [Net.Http.StringContent]::new($jsonBody, [Text.Encoding]::UTF8, 'application/json')
    }
    $response = $Client.SendAsync($req).GetAwaiter().GetResult()
    $bytes = $response.Content.ReadAsByteArrayAsync().GetAwaiter().GetResult()
    $text = [Text.Encoding]::UTF8.GetString($bytes)
    $status = [int]$response.StatusCode
    $response.Dispose()
    $req.Dispose()
    $data = $null
    try { $data = Parse-Json $text } catch {}
    return @{ Status = $status; Data = $data; Raw = $text }
}

function Invoke-TestCleanup {
    . "$PSScriptRoot/compose-env.ps1"
    $sql = @'
BEGIN;

CREATE TEMP TABLE tmp_dirty_users AS
SELECT id FROM identity.users
WHERE id <> 'stage2-jdbc-user'
  AND (
    username LIKE 's67!_%' ESCAPE '!'
    OR username LIKE 'ag7!_%' ESCAPE '!'
    OR username LIKE 'ui!_%' ESCAPE '!'
    OR username LIKE 's45!_%' ESCAPE '!'
    OR username LIKE 's45live!_%' ESCAPE '!'
    OR username LIKE 's3!_%' ESCAPE '!'
  );

CREATE TEMP TABLE tmp_dirty_listings AS
SELECT id FROM trade.listings
WHERE id <> 'stage2-jdbc-listing'
  AND (
    seller_id IN (SELECT id FROM tmp_dirty_users)
    OR title LIKE '%S3 round%'
    OR title LIKE '%S2 permission fixture%'
    OR title LIKE '%S4 manual%'
    OR title LIKE '%选机实测A%'
    OR title LIKE '%UI手机!_%' ESCAPE '!'
    OR title LIKE '%UI笔记本!_%' ESCAPE '!'
    OR title LIKE '%UI平板!_%' ESCAPE '!'
    OR title LIKE '%本机架构回归商品%'
    OR title LIKE '%本机 UI 端到端验收%'
    OR description LIKE '%本机架构回归商品%'
    OR description LIKE '%本机 UI 端到端验收%'
  );

SELECT 'DIRTY_ORDERS=' || count(*) FROM trade.orders
WHERE listing_id IN (SELECT id FROM tmp_dirty_listings)
   OR buyer_id IN (SELECT id FROM tmp_dirty_users);
SELECT 'DIRTY_LISTINGS=' || count(*) FROM tmp_dirty_listings;
SELECT 'DIRTY_USERS=' || count(*) FROM tmp_dirty_users;

DELETE FROM trade.orders
WHERE listing_id IN (SELECT id FROM tmp_dirty_listings)
   OR buyer_id IN (SELECT id FROM tmp_dirty_users);

DELETE FROM trade.listings
WHERE id IN (SELECT id FROM tmp_dirty_listings);

DELETE FROM identity.users
WHERE id IN (SELECT id FROM tmp_dirty_users);

SELECT 'PROBE_USER=' || count(*) FROM identity.users WHERE id = 'stage2-jdbc-user';
SELECT 'PROBE_LISTING=' || count(*) FROM trade.listings WHERE id = 'stage2-jdbc-listing';
SELECT 'REMAINING_ON_SALE=' || count(*) FROM trade.listings WHERE status = 'ON_SALE';

COMMIT;
'@
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = @($sql | & docker compose exec -T db runuser -u omm -- env GAUSSHOME=/usr/local/opengauss LD_LIBRARY_PATH=/usr/local/opengauss/lib PGCLIENTENCODING=UTF8 /usr/local/opengauss/bin/gsql -X -d postgres -p 5432 -tA -v ON_ERROR_STOP=1 2>&1 | ForEach-Object { "$_" })
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($LASTEXITCODE -ne 0) {
        throw "清理自动化测试脏数据失败: $($output -join ' ')"
    }
    $metrics = @{}
    foreach ($line in $output) {
        if ($line -match '^([A-Z_]+)=([0-9]+)$') {
            $metrics[$Matches[1]] = [int]$Matches[2]
        }
    }
    Write-Host ("[CLEAN] 已清理测试订单 {0} 笔、测试商品 {1} 件、测试账号 {2} 个；持久化探针保留 user={3} listing={4}；剩余在售 {5} 件。" -f `
        $metrics['DIRTY_ORDERS'], $metrics['DIRTY_LISTINGS'], $metrics['DIRTY_USERS'], `
        $metrics['PROBE_USER'], $metrics['PROBE_LISTING'], $metrics['REMAINING_ON_SALE'])
    return $metrics
}

function Get-SeedListingsPlan {
    # 42 realistic active digital listings:
    # - 18 phones (7 brands, 14 models), 14 laptops (5 brands, 11 models), 10 pads (2 brands, 6 models)
    # - Pricing mix vs mock-prices.csv quartiles: 13 bargain (<Q25, 31%), 21 reasonable (Q25..Q75, 50%), 8 above Q75 (19%)
    # - Interleaved across categories so every page displays a rich, balanced storefront
    return @(
        # --- Wave 1 (older timestamps -> Page 3 & bottom of Page 2) ---
        @{
            seller = 'wu_campus'; category = 'phone'; skuId = 'phone.find_x9_pro.16.512'; priceFen = 352000; tier = 'bargain'
            title = 'OPPO Find X9 Pro 512GB 单机实惠出'
            description = '个人自用 OPPO Find X9 Pro 16GB/512GB，轻度使用，电池健康 80%–89%，此前做过官方维修更换过一次尾插。如实说明机身中框左下角有一处边框磕碰，其余功能正常，本次单机无配件低价出，支持当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.80_89'); 'phone.repair'=@('phone.repair.official'); 'phone.defects'=@('phone.defects.frame_dent'); 'phone.accessories'=@('phone.accessories.none') }
        },
        @{
            seller = 'chen_studio'; category = 'laptop'; skuId = 'laptop.omen_pro16.16.1024.5060'; priceFen = 555000; tier = 'reasonable'
            title = '惠普 暗影精灵 Pro 16 2026 16GB+1TB RTX 5060'
            description = '工作室剪辑备机出闲置 暗影精灵 Pro 16 2026 16GB 内存 1TB 硬盘 RTX 5060，轻度使用，续航 3–6 小时，平时一直外接键鼠所以自带键盘状态：未知，建议现场逐键核实；外观未发现明显瑕疵。附带电源适配器，支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.light'); 'laptop.endurance'=@('laptop.endurance.3_6'); 'laptop.keyboard'=@('laptop.keyboard.unknown'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter') }
        },
        @{
            seller = 'wu_campus'; category = 'pad'; skuId = 'pad.matepad_air.8.256.wifi'; priceFen = 162000; tier = 'reasonable'
            title = 'MatePad Air (2026) 256GB 轻度使用网课平价出'
            description = '自用网课机 MatePad Air (2026) 8GB/256GB Wi-Fi 版，轻度使用，电池健康 80%–89%，无已知维修。如实告知边框右下角有一处轻微边框磕碰，屏幕显示与触控均正常，本次单机无配件出售，支持当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.light'); 'pad.battery'=@('pad.battery.80_89'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.frame_dent'); 'pad.accessories'=@('pad.accessories.none') }
        },
        @{
            seller = 'zhou_tech'; category = 'phone'; skuId = 'phone.pixel10.12.256'; priceFen = 298000; tier = 'bargain'
            title = 'Google Pixel 10 256GB 原生安卓备用机急出'
            description = '自己海淘买来体验原生系统的 Pixel 10 12GB+256GB，轻度使用当备用机，电池健康 90% 及以上，无已知维修，机身未发现明显瑕疵。随机器带一根数据线，价格实在，支持当面验机交易。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.cable') }
        },
        @{
            seller = 'lin_digital'; category = 'laptop'; skuId = 'laptop.zhan66.16.512'; priceFen = 322000; tier = 'reasonable'
            title = '惠普 战66 2026 16GB+512GB 办公耐用轻薄本'
            description = '日常做表格和写文档用的 战66 2026 16GB 内存 512GB 硬盘，轻度使用，续航 6 小时及以上，键盘正常，外观未发现明显瑕疵。附带电源适配器和电脑包，接口齐全适合学生与职场办公，支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.light'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.bag') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.magic8_pro.16.512'; priceFen = 396000; tier = 'reasonable'
            title = '荣耀 Magic 8 Pro 512GB 大内存自用实惠出'
            description = '自用 荣耀 Magic 8 Pro 16GB/512GB，轻度使用，电池健康 80%–89%，无已知维修。如实告知屏幕左下角有浅层屏幕划痕，亮屏正常使用几乎看不出，已按成色合理定价。附带数据线，支持当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.80_89'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.screen_scratch'); 'phone.accessories'=@('phone.accessories.cable') }
        },
        @{
            seller = 'zhou_tech'; category = 'pad'; skuId = 'pad.matepad_pro_12_2.12.512.wifi'; priceFen = 368000; tier = 'reasonable'
            title = 'MatePad Pro 12.2 (2026) 512GB 近新配键盘套'
            description = '亲戚闲置转给我的 MatePad Pro 12.2 (2026) 12GB/512GB Wi-Fi 版，成色近新，电池健康 90% 及以上，因非本人首购故维修情况：未知，整机未发现明显瑕疵。附带充电器和键盘保护套，支持线下当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.like_new'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.unknown'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.keyboard') }
        },
        @{
            seller = 'chen_studio'; category = 'phone'; skuId = 'phone.vivo_x300.12.256'; priceFen = 322000; tier = 'reasonable'
            title = 'vivo X300 256GB 轻度使用人像拍照出片'
            description = '女生自用 vivo X300 12GB/256GB，轻度使用，电池健康 90% 及以上，无已知维修，检查下来未发现明显瑕疵。随机器附带充电头和数据线，平时主要用来拍日常和刷视频，支持当面验机交易。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable') }
        },
        @{
            seller = 'zhou_tech'; category = 'laptop'; skuId = 'laptop.rog_strix.16.1024.5060'; priceFen = 708000; tier = 'reasonable'
            title = 'ROG 魔霸新锐 2026 RTX 5060 16GB+1TB 电竞本自用'
            description = '自用 ROG 魔霸新锐 2026 16GB 内存 1TB 硬盘 RTX 5060 独显，轻度使用，续航 3–6 小时，常用按键有轻微键帽磨损，机身外壳边角有一道外壳划痕已如实说明，散热和游戏运行稳定。附带原装电源适配器，支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.light'); 'laptop.endurance'=@('laptop.endurance.3_6'); 'laptop.keyboard'=@('laptop.keyboard.worn'); 'laptop.defects'=@('laptop.defects.case_scratch'); 'laptop.accessories'=@('laptop.accessories.adapter') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.mate80.12.256'; priceFen = 442000; tier = 'reasonable'
            title = '自用 HUAWEI Mate 80 256GB 轻度使用带快充'
            description = '家人换机闲置一台 HUAWEI Mate 80 12GB/256GB，日常轻度使用非常爱惜，电池健康 90% 及以上，无已知维修，外观和功能未发现明显瑕疵。随机器附带充电头和数据线，支持当面验机后确认。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable') }
        },
        @{
            seller = 'chen_studio'; category = 'pad'; skuId = 'pad.ipad_air_11_m4.8.256.cellular'; priceFen = 406000; tier = 'reasonable'
            title = 'iPad Air 11 (M4) 256GB 蜂窝版带手写笔'
            description = '外出通勤看文献用的 iPad Air 11 (M4) 8GB/256GB 蜂窝版，插卡随时联网很方便，轻度使用，电池健康 90% 及以上，无已知维修，未发现明显瑕疵。附带充电器和手写笔，支持当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.light'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.stylus') }
        },
        @{
            seller = 'wu_campus'; category = 'phone'; skuId = 'phone.iphone17.8.512'; priceFen = 418000; tier = 'bargain'
            title = '急出 iPhone 17 512GB 大容量轻度使用'
            description = '换大屏手机低价出这台 iPhone 17 512GB，轻度使用，电池健康 80%–89%，无已知维修。如实说明屏幕有细微屏幕划痕，贴膜后日常观看不太明显，不介意再拍。附带数据线，不含其他配件，支持当面验机或顺丰发货。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.80_89'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.screen_scratch'); 'phone.accessories'=@('phone.accessories.cable') }
        },
        @{
            seller = 'chen_studio'; category = 'laptop'; skuId = 'laptop.pro14_m5pro.32.2048'; priceFen = 1398000; tier = 'reasonable'
            title = 'MacBook Pro 14 (M5 Pro) 32GB+2TB 大内存开发主力机'
            description = '工作室升级台式机出这台 MacBook Pro 14 (M5 Pro) 32GB 内存 2TB 硬盘，轻度使用，续航 6 小时及以上，键盘正常，外观与屏幕未发现明显瑕疵。随机器附带原装电源适配器，支持当面验机查验序列号。'
            cond = @{ 'laptop.condition'=@('laptop.condition.light'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter') }
        },
        @{
            seller = 'zhou_tech'; category = 'phone'; skuId = 'phone.pixel11.12.256'; priceFen = 478000; tier = 'reasonable'
            title = '自用 Pixel 11 256GB 成色近新带原盒'
            description = '工作室开发调试用机出闲置，Pixel 11 12GB/256GB 平时放在桌面很少带出门，成色近新，电池健康 90% 及以上，无已知维修，未发现明显瑕疵。附带原包装和数据线，诚心交易支持当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'pad'; skuId = 'pad.ipad_pro_11_m5.12.256.wifi'; priceFen = 508000; tier = 'bargain'
            title = 'iPad Pro 11 (M5) 256GB 轻度使用好价出'
            description = '换 13 寸大屏出这台 iPad Pro 11 (M5) 12GB/256GB Wi-Fi 版，轻度使用，电池健康 80%–89%，无已知维修。如实说明屏幕边缘有轻微屏幕划痕，贴类纸膜后日常书写不影响，已按瑕疵让利。附带充电器，支持当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.light'); 'pad.battery'=@('pad.battery.80_89'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.screen_scratch'); 'pad.accessories'=@('pad.accessories.charger') }
        },
        @{
            seller = 'lin_digital'; category = 'laptop'; skuId = 'laptop.zhan66.32.1024'; priceFen = 458000; tier = 'above'
            title = '战66 2026 32GB+1TB 大内存近新全套办公本'
            description = '高配版 战66 2026 32GB 内存 1TB 硬盘，入手后几乎放在办公室使用，成色近新，续航 6 小时及以上，键盘正常，未发现明显瑕疵。电源适配器、电脑包和原包装全部齐全，支持同城面交验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.bag','laptop.accessories.box') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.magic8.12.256'; priceFen = 348000; tier = 'reasonable'
            title = '自用 荣耀 Magic 8 256GB 成色近新护眼屏'
            description = '个人自用 荣耀 Magic 8 12GB/256GB，买了不到半年平时保护得很好，成色近新，电池健康 90% 及以上，无已知维修，未发现明显瑕疵。随单附带充电头和数据线，支持当面验机或同城自提。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable') }
        },
        @{
            seller = 'zhou_tech'; category = 'laptop'; skuId = 'laptop.xps14.16.512'; priceFen = 818000; tier = 'reasonable'
            title = '自用 Dell XPS 14 2026 16GB+512GB 近新精致超极本'
            description = '个人自用 Dell XPS 14 2026 16GB 内存 512GB 硬盘，铝合金机身做工扎实，成色近新，续航 6 小时及以上，键盘正常，整机未发现明显瑕疵。附带电源适配器和原包装，欢迎当面验机体验。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.box') }
        },
        @{
            seller = 'chen_studio'; category = 'phone'; skuId = 'phone.pixel11.16.512'; priceFen = 562000; tier = 'reasonable'
            title = 'Pixel 11 16GB+512GB 顶配近新箱说齐全'
            description = '自用顶配 Pixel 11 16GB/512GB，成色近新，电池健康 90% 及以上，无已知维修，整机检查未发现明显瑕疵。附带充电头、数据线和原包装，成色讲究适合长期主力使用，支持同城面交验机。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'pad'; skuId = 'pad.matepad_pro_12_2.12.256.wifi'; priceFen = 266000; tier = 'bargain'
            title = 'MatePad Pro 12.2 (2026) 256GB 轻度使用好价速出'
            description = '宿舍追剧记笔记用的 MatePad Pro 12.2 (2026) 12GB/256GB Wi-Fi 版，轻度使用，电池健康 90% 及以上，无已知维修，屏幕和外壳未发现明显瑕疵。附带充电器，好价速出支持当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.light'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger') }
        },
        @{
            seller = 'zhou_tech'; category = 'phone'; skuId = 'phone.find_x9.12.256'; priceFen = 352000; tier = 'reasonable'
            title = '自用 OPPO Find X9 256GB 近新轻薄手感好'
            description = '自用 OPPO Find X9 12GB/256GB，成色近新，电池健康 90% 及以上，无已知维修，外观功能均未发现明显瑕疵。附带原装充电头、数据线与原包装，诚心转让，支持当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'lin_digital'; category = 'laptop'; skuId = 'laptop.y7000p.32.1024.5070'; priceFen = 882000; tier = 'reasonable'
            title = '拯救者 Y7000P 2026 32GB+1TB RTX 5070 近新游戏本'
            description = '自用高配 拯救者 Y7000P 2026 32GB 内存 1TB 硬盘 RTX 5070 独显，平时玩游戏时间很少，成色近新，续航 3–6 小时，键盘正常，未发现明显瑕疵。附带电源适配器和原包装，欢迎当面烤机验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.3_6'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.box') }
        },

        # --- Wave 2 (newest 20 items -> Page 1 showcase, rich mix of phones/laptops/pads & all price tiers) ---
        @{
            seller = 'chen_studio'; category = 'phone'; skuId = 'phone.iphone18_pro.12.512'; priceFen = 619000; tier = 'bargain'
            title = 'iPhone 18 Pro 512GB 轻度使用诚心让利出'
            description = '帮朋友代出闲置 iPhone 18 Pro 512GB，轻度使用，电池健康 80%–89%，因非一手入手所以维修情况：未知，不做额外保证。外观如实说明右上角有一处边框磕碰，功能一切正常，附带数据线，支持线下当面验机核实。'
            cond = @{ 'phone.condition'=@('phone.condition.light'); 'phone.battery'=@('phone.battery.80_89'); 'phone.repair'=@('phone.repair.unknown'); 'phone.defects'=@('phone.defects.frame_dent'); 'phone.accessories'=@('phone.accessories.cable') }
        },
        @{
            seller = 'zhou_tech'; category = 'laptop'; skuId = 'laptop.alienware16.32.1024.5070'; priceFen = 1435000; tier = 'above'
            title = 'Alienware 16 Area-51 2026 32GB+1TB RTX 5070 近新箱说全'
            description = '发烧友自用 Alienware 16 Area-51 2026 32GB 内存 1TB 硬盘 RTX 5070 独显，成色近新，续航 3–6 小时，键盘正常灯光绚丽，整机未发现明显瑕疵。电源适配器、原装电脑包和原包装都在，支持同城当面验机烤机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.3_6'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.bag','laptop.accessories.box') }
        },
        @{
            seller = 'lin_digital'; category = 'pad'; skuId = 'pad.matepad_pro_max.16.1024.cellular'; priceFen = 588000; tier = 'above'
            title = 'MatePad Pro Max 13.2 (2026) 1TB 蜂窝版满配全家桶'
            description = '顶配生产力平板 MatePad Pro Max 13.2 (2026) 16GB/1TB 蜂窝版，成色近新，电池健康 90% 及以上，无已知维修，整机未发现明显瑕疵。附带充电器、手写笔、键盘保护套和原包装全套，欢迎当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.like_new'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.stylus','pad.accessories.keyboard','pad.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'phone'; skuId = 'phone.xiaomi17.12.256'; priceFen = 369000; tier = 'reasonable'
            title = '自用 Xiaomi 17 256GB 小屏旗舰近新箱说全'
            description = '个人自用 Xiaomi 17 12GB/256GB，小屏单手握持非常舒服，成色近新，电池健康 90% 及以上，无已知维修，整机未发现明显瑕疵。附带充电头、数据线和原包装，诚心出售支持线下当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'laptop'; skuId = 'laptop.tianxuan7.16.1024.5060'; priceFen = 599000; tier = 'bargain'
            title = '华硕 天选 7 Pro 2026 RTX 5060 近新高颜值急出'
            description = '室友换台式机让我帮出 天选 7 Pro 2026 16GB 内存 1TB 硬盘 RTX 5060，成色近新，续航 3–6 小时，键盘正常，外观检查未发现明显瑕疵。随机器带电源适配器和原包装，价格比行情低不少，支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.3_6'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.box') }
        },
        @{
            seller = 'chen_studio'; category = 'phone'; skuId = 'phone.vivo_x300_pro.16.512'; priceFen = 522000; tier = 'above'
            title = 'vivo X300 Pro 16GB+512GB 影像顶配近新全套'
            description = '摄影工作室备用机出闲置，vivo X300 Pro 16GB/512GB 成色近新，电池健康 90% 及以上，无已知维修，镜头与外观未发现明显瑕疵。充电头、数据线和原包装都在，欢迎同城当面验机试拍。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'zhou_tech'; category = 'pad'; skuId = 'pad.matepad_pro_max.12.512.wifi'; priceFen = 428000; tier = 'reasonable'
            title = '华为 MatePad Pro Max 13.2 (2026) 512GB 近新带手写笔'
            description = '自用大屏柔光板 MatePad Pro Max 13.2 (2026) 12GB/512GB Wi-Fi 版，成色近新，电池健康 90% 及以上，无已知维修，未发现明显瑕疵。附带充电器和手写笔，看文献和记笔记体验很舒适，支持当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.like_new'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.stylus') }
        },
        @{
            seller = 'wu_campus'; category = 'laptop'; skuId = 'laptop.xiaoxin_pro14.16.512'; priceFen = 395000; tier = 'bargain'
            title = '小新 Pro 14 2026 16GB+512GB 近新轻薄学习本'
            description = '考研结束后闲置的小新 Pro 14 2026 16GB 内存 512GB 硬盘，图书馆网课和写论文用，成色近新，续航 6 小时及以上，键盘正常，整体未发现明显瑕疵。附带电源适配器，诚心出支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.pura80_pro.12.512'; priceFen = 596000; tier = 'above'
            title = 'HUAWEI Pura 80 Pro 512GB 影像旗舰近新全套'
            description = '出门旅拍用过几次的 HUAWEI Pura 80 Pro 12GB/512GB，平时都放防潮箱保管，成色近新，电池健康 90% 及以上，无已知维修，镜头与机身未发现明显瑕疵。带充电头、数据线及原包装，欢迎当面验机试拍。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'pad'; skuId = 'pad.ipad_air_11_m4.8.128.wifi'; priceFen = 305000; tier = 'bargain'
            title = 'iPad Air 11 (M4) 128GB 近新学生党性价比好价'
            description = '买来上网课用的 iPad Air 11 (M4) 8GB/128GB Wi-Fi 版，用得不多成色近新，电池健康 90% 及以上，无已知维修，机身未发现明显瑕疵。附带充电器和原包装，低于行情诚心快出，支持同城当面验机。'
            cond = @{ 'pad.condition'=@('pad.condition.like_new'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.box') }
        },
        @{
            seller = 'zhou_tech'; category = 'laptop'; skuId = 'laptop.thinkpad_x1.32.1024'; priceFen = 978000; tier = 'reasonable'
            title = 'ThinkPad X1 Carbon Aura 2026 32GB+1TB 商务轻薄近新'
            description = '商务出差备用机出闲置，ThinkPad X1 Carbon Aura 2026 32GB 内存 1TB 硬盘，成色近新，续航 6 小时及以上，键盘正常敲击回弹利落，整机未发现明显瑕疵。附带电源适配器和电脑包，支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.bag') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.xiaomi17_pro.16.512'; priceFen = 479000; tier = 'bargain'
            title = 'Xiaomi 17 Pro 16GB+512GB 近新好价急出'
            description = '换折叠屏闲置这台 Xiaomi 17 Pro 16GB/512GB，成色近新，电池健康 90% 及以上，无已知维修，机身和屏幕未发现明显瑕疵。附带快充充电头和数据线，价格低于近期行情诚心快出，支持当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable') }
        },
        @{
            seller = 'chen_studio'; category = 'pad'; skuId = 'pad.ipad_pro_13_m5.12.512.wifi'; priceFen = 862000; tier = 'reasonable'
            title = 'iPad Pro 13 (M5) 512GB 配键盘保护套近新出'
            description = '画插画和移动轻办公用的 iPad Pro 13 (M5) 12GB/512GB Wi-Fi 版，成色近新，电池健康 90% 及以上，无已知维修，外观与屏幕未发现明显瑕疵。附带充电器和键盘保护套，支持当面验机核对。'
            cond = @{ 'pad.condition'=@('pad.condition.like_new'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.keyboard') }
        },
        @{
            seller = 'chen_studio'; category = 'laptop'; skuId = 'laptop.pro14_m5pro.24.1024'; priceFen = 1338000; tier = 'above'
            title = 'MacBook Pro 14 (M5 Pro) 24GB+1TB 近新全套开发剪辑'
            description = '个人开发剪辑用机，MacBook Pro 14 (M5 Pro) 24GB 内存 1TB 固态硬盘，平时外接显示器使用极爱惜，成色近新，续航 6 小时及以上，键盘正常，未发现明显瑕疵。附带电源适配器、电脑包和原包装，支持同城当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.bag','laptop.accessories.box') }
        },
        @{
            seller = 'zhou_tech'; category = 'phone'; skuId = 'phone.mate80.12.512'; priceFen = 515000; tier = 'bargain'
            title = '个人自用 HUAWEI Mate 80 512GB 近新急出'
            description = '公司年会抽中自用了一段时间的 HUAWEI Mate 80 12GB/512GB，成色近新，电池健康 90% 及以上，无已知维修，未发现明显瑕疵。配有原装充电头、数据线和原包装，想快点出回血，支持线下当面验机。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'laptop'; skuId = 'laptop.y7000p.16.1024.5060'; priceFen = 578000; tier = 'bargain'
            title = '拯救者 Y7000P 2026 RTX 5060 学生毕业急出'
            description = '大四毕业离校急出 拯救者 Y7000P 2026 16GB 内存 1TB 硬盘 RTX 5060 独显，宿舍桌面轻度使用，续航 3–6 小时，平时外接机械键盘所以自带键盘正常，机身未发现明显瑕疵。附带电源适配器和电脑包，支持校内或同城当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.light'); 'laptop.endurance'=@('laptop.endurance.3_6'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.bag') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.iphone18_pro.12.256'; priceFen = 788000; tier = 'above'
            title = '个人自用 iPhone 18 Pro 256GB 近新全套原盒'
            description = '买来当主力机没多久因为工作改用双持转手，iPhone 18 Pro 256GB 成色近新，电池健康 90% 及以上，无已知维修，整体未发现明显瑕疵。配齐充电头、数据线和原包装，成色讲究，欢迎预约当面验机核对。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        },
        @{
            seller = 'wu_campus'; category = 'pad'; skuId = 'pad.ipad_pro_11_m5.12.256.wifi'; priceFen = 668000; tier = 'above'
            title = '自用 iPad Pro 11 (M5) 256GB 带手写笔近新全套'
            description = '考研刷题记笔记自用的 iPad Pro 11 (M5) 12GB/256GB Wi-Fi 版，成色近新，电池健康 90% 及以上，无已知维修，屏幕和机身未发现明显瑕疵。随机器配齐充电器、手写笔和原包装，支持当面验机测试笔触。'
            cond = @{ 'pad.condition'=@('pad.condition.like_new'); 'pad.battery'=@('pad.battery.90_plus'); 'pad.repair'=@('pad.repair.none'); 'pad.defects'=@('pad.defects.none'); 'pad.accessories'=@('pad.accessories.charger','pad.accessories.stylus','pad.accessories.box') }
        },
        @{
            seller = 'chen_studio'; category = 'laptop'; skuId = 'laptop.air_m5.16.512'; priceFen = 658000; tier = 'bargain'
            title = '自用 MacBook Air 13 (M5) 16GB+512GB 近新办公好价'
            description = '换公司配机出闲置 MacBook Air 13 (M5) 16GB 内存 512GB 硬盘，成色近新，续航 6 小时及以上，键盘正常，整机检查未发现明显瑕疵。附带电源适配器和原包装，轻薄适合办公写代码，支持当面验机。'
            cond = @{ 'laptop.condition'=@('laptop.condition.like_new'); 'laptop.endurance'=@('laptop.endurance.6_plus'); 'laptop.keyboard'=@('laptop.keyboard.normal'); 'laptop.defects'=@('laptop.defects.none'); 'laptop.accessories'=@('laptop.accessories.adapter','laptop.accessories.box') }
        },
        @{
            seller = 'lin_digital'; category = 'phone'; skuId = 'phone.iphone17.8.256'; priceFen = 458000; tier = 'reasonable'
            title = '自用 iPhone 17 256GB 近新箱说全'
            description = '个人日常主力机换新出，iPhone 17 256GB 平时一直戴壳贴膜，成色近新，电池健康 90% 及以上，无已知维修，外观和功能均未发现明显瑕疵。随机器附带原装充电头、数据线和原包装，支持同城当面验机交易。'
            cond = @{ 'phone.condition'=@('phone.condition.like_new'); 'phone.battery'=@('phone.battery.90_plus'); 'phone.repair'=@('phone.repair.none'); 'phone.defects'=@('phone.defects.none'); 'phone.accessories'=@('phone.accessories.charger','phone.accessories.cable','phone.accessories.box') }
        }
    )
}

function Invoke-SeedListings {
    $client = [Net.Http.HttpClient]::new()
    $client.Timeout = [TimeSpan]::FromSeconds(30)
    try {
        # 1. Authenticate or register 4 realistic local demo sellers
        $sellers = @('lin_digital', 'chen_studio', 'zhou_tech', 'wu_campus')
        $tokens = @{}
        $overridePassword = $env:SEED_DEMO_PASSWORD
        foreach ($username in $sellers) {
            $password = if ($overridePassword -and $overridePassword.Length -ge 10) {
                $overridePassword
            } else {
                "IdleLocalDemo#$($username)-2026"
            }
            $login = Invoke-Api $client 'POST' '/api/auth/login' @{ username = $username; password = $password }
            if ($login.Status -eq 401) {
                $reg = Invoke-Api $client 'POST' '/api/auth/register' @{ username = $username; password = $password }
                if ($reg.Status -ne 201 -and $reg.Status -ne 409) {
                    throw "注册演示账号 $username 失败: HTTP $($reg.Status) $($reg.Raw)"
                }
                $login = Invoke-Api $client 'POST' '/api/auth/login' @{ username = $username; password = $password }
            }
            if ($login.Status -ne 200 -or -not $login.Data.accessToken) {
                throw "登录演示账号 $username 失败: HTTP $($login.Status)"
            }
            $tokens[$username] = $login.Data.accessToken
        }

        # 2. Load live catalog metadata per category
        $catalogs = @{}
        $skuMaps = @{}
        foreach ($cat in @('phone', 'laptop', 'pad')) {
            $resp = Invoke-Api $client 'GET' "/api/trade/catalog?category=$cat"
            if ($resp.Status -ne 200) { throw "获取品类 $cat 字典失败: HTTP $($resp.Status)" }
            $catalogs[$cat] = $resp.Data
            $map = @{}
            foreach ($sku in $resp.Data.skus) { $map[$sku.id] = $sku }
            $skuMaps[$cat] = $map
        }

        # 3. Collect all currently ON_SALE titles for idempotency
        $existingTitles = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $offset = 0
        while ($true) {
            $page = Invoke-Api $client 'GET' "/api/trade/listings?limit=100&offset=$offset"
            if ($page.Status -ne 200) { throw "查询现有在售列表失败: HTTP $($page.Status)" }
            $pageItems = @($page.Data.items)
            foreach ($it in $pageItems) {
                if ($it.title) { $null = $existingTitles.Add([string]$it.title) }
            }
            if ($pageItems.Count -lt 100) { break }
            $offset += 100
        }

        # 4. Publish planned listings idempotently
        $plan = Get-SeedListingsPlan
        $created = 0
        $skipped = 0
        $auditPassed = 0
        $auditFailed = 0
        $catCounts = @{ phone = 0; laptop = 0; pad = 0 }
        $tierCounts = @{ bargain = 0; reasonable = 0; above = 0 }

        foreach ($item in $plan) {
            $cat = $item.category
            $catCounts[$cat]++
            $tierCounts[$item.tier]++

            $sku = $skuMaps[$cat][$item.skuId]
            if ($null -eq $sku) { throw "字典中未找到 SKU: $($item.skuId)" }

            $selections = [ordered]@{}
            foreach ($k in $sku.configuration.Keys) {
                $selections[$k] = @([string]$sku.configuration[$k])
            }
            foreach ($k in $item.cond.Keys) {
                $selections[$k] = @($item.cond[$k])
            }

            $payload = [ordered]@{
                category       = $cat
                catalogVersion = $catalogs[$cat].version
                skuId          = $item.skuId
                selections     = $selections
                title          = $item.title
                description    = $item.description
                priceFen       = [long]$item.priceFen
            }

            if ($VerifyAudit) {
                $audit = Invoke-Api $client 'POST' '/api/trade/drafts/audit' $payload $tokens[$item.seller]
                if ($audit.Status -ne 200 -or -not $audit.Data.passed) {
                    $auditFailed++
                    $warns = @($audit.Data.items | Where-Object { $_.level -eq 'WARN' } | ForEach-Object { "$($_.field):$($_.message)" }) -join '; '
                    Write-Warning "[AUDIT FAIL] $($item.title) -> $warns"
                } else {
                    $auditPassed++
                }
            }

            if ($existingTitles.Contains($item.title)) {
                $skipped++
                continue
            }

            $pub = Invoke-Api $client 'POST' '/api/trade/listings' $payload $tokens[$item.seller]
            if ($pub.Status -ne 201) {
                throw "发布商品失败 [$($item.title)]: HTTP $($pub.Status) $($pub.Raw)"
            }
            $null = $existingTitles.Add($item.title)
            $created++
            Start-Sleep -Milliseconds 15
        }

        if ($VerifyAudit -and $auditFailed -gt 0) {
            throw "发布前合规自检存在 $auditFailed 项未通过（通过 $auditPassed 项），请修正文案后再试。"
        }

        Write-Host ("[SEED] 计划 {0} 件（手机 {1} / 笔记本 {2} / 平板 {3}；捡漏 {4} / 合理 {5} / 略高 {6}）：本次新上架 {7} 件，已存在跳过 {8} 件。" -f `
            $plan.Count, $catCounts.phone, $catCounts.laptop, $catCounts.pad, `
            $tierCounts.bargain, $tierCounts.reasonable, $tierCounts.above, `
            $created, $skipped)
        if ($VerifyAudit) {
            Write-Host ("[AUDIT] 全部 {0}/{1} 件商品通过发布前合规自检（0 WARN）。" -f $auditPassed, $plan.Count)
        }
    } finally {
        $client.Dispose()
    }
}

Push-Location $projectRoot
try {
    if ($CleanTestData) { $null = Invoke-TestCleanup }
    if ($SeedListings) { Invoke-SeedListings }
} finally {
    Pop-Location
}
