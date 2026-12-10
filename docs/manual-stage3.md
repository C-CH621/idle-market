# 阶段 3 本机实测与人工截图

入口：http://127.0.0.1:8080 。使用 PowerShell 7；所有命令从项目根目录执行。截图、录屏由你手动完成，保存到 `docs/evidence/local/`，不要拍到密码、JWT、Authorization、`.env` 或 `.local/run/*` 的凭据文件。

## 构建、数据库与启动

已有 `.env` 与数据库卷可以继续使用，无需外部模型 API Key。不要覆盖 `.env` 或删除数据库卷。`JWT_SECRET` 未配置时，启动脚本会在忽略的 `.local/run/jwt.secret` 中生成本机专用随机密钥，三个服务共用；默认有效期 7200 秒。

```powershell
# 在 PowerShell 中进入项目根目录
. ./scripts/env.ps1
docker compose up -d db
docker compose exec -T db bash /project-db/init.sh
./scripts/stop-local.ps1
# 构建后端，并执行单元测试和真实 openGauss 事务集成测试
./scripts/test-db.ps1
npm.cmd --prefix web ci
npm.cmd --prefix web test
npm.cmd --prefix web run build
./scripts/start-local.ps1
./scripts/smoke-stage3.ps1
npm.cmd --prefix web run test:browser:stage3
Start-Process 'http://127.0.0.1:8080'
```

`start-local.ps1 -Build` 先停止本项目 Java/Nginx 再构建，以避免 Windows 占用 JAR。`test-db.ps1` 也会重新封装 JAR；若 Windows 报文件占用，先 `./scripts/stop-local.ps1`，测试后再 `./scripts/start-local.ps1`。本窗已实测所需环境，服务会保持启动。测试不会删除现有业务数据；集成测试只清理自身随机生成的商品与订单。

## 三个账号与浏览器流程

先设置一个专用的本机演示密码（至少 10 字符），该命令通过隐藏输入获取密码，只在本机保存短期令牌，不保存密码。再次 Setup 会登录原账号并保留已记录的商品 ID；原账号已存在时必须使用相同密码。

```powershell
./scripts/demo-stage3.ps1 -Step Setup
```

默认账号为 `stage3_seller`、`stage3_buyera`、`stage3_buyerb`。在三个独立浏览器会话中分别登录；也可以使用从地址栏单独打开的三个标签页，各页分别登录，避免复制已登录标签页。登录态保存在当前标签页的 sessionStorage，刷新页面后仍可继续。

浏览器手动流程和下面的 PowerShell 流程是两种验收方式。选择一种创建商品；若混用，按商品 ID 核对，不要把两个同名商品混为一笔交易。

1. 卖家进入“发布闲置”，选择手机并填完选项；输入标题、详情、售价，勾选价格确认并发布。拍摄 `31-phone-published.png`，包含商品 ID、版本、选项标签、价格和在售状态。
2. 买家 A 搜索标题，打开详情后下单，拍摄 `32-phone-pending.png`，包含商品 ID、订单 ID 和“待确认”。刷新页面后点击“确认成交”，拍摄 `33-phone-completed.png`；卖家刷新“我的订单”可见成交。商品详情为“已售”，搜索列表不再出现它。
3. 卖家发布笔记本；买家 A 搜索、下单，然后取消。拍摄 `34-laptop-cancelled.png`，保留取消订单号；此时商品重新在售。
4. 买家 B 搜索同一个笔记本并下单，拍摄 `35-laptop-buyer-b.png`。商品 ID 相同，新订单号与买家 A 的取消订单号不同。买家 B 可继续确认成交。卖家“我的订单”保留两笔笔记本订单，拍摄 `36-laptop-order-history.png`。

仅买家能确认成交；待确认订单的买卖双方均可取消；其他账号无权操作。已完成和已取消订单没有后续操作按钮，后端也会拒绝再次转换。

## 分步 PowerShell 交易与状态留存

先完成 Setup。以下每一步只输出业务 ID、状态、价格和账号名，并自动写入 `docs/evidence/local/stage3-demo-stage3-<Step>.json`。可在每步后截图命令行与相应浏览器页面；不要打开 `.local/run/stage3-demo-stage3.json`，其中含临时令牌。

```powershell
# 卖家发布手机 → 买家 A 下单 → 同键重放 → 确认成交
./scripts/demo-stage3.ps1 -Step PhonePublish
./scripts/demo-stage3.ps1 -Step PhoneOrder        # 首次 HTTP 201
./scripts/demo-stage3.ps1 -Step PhoneOrder        # HTTP 200，orderId 相同
./scripts/demo-stage3.ps1 -Step PhoneComplete     # COMPLETED / SOLD

# 卖家发布笔记本 → 买家 A 下单并取消 → 买家 B 购买
./scripts/demo-stage3.ps1 -Step LaptopPublish
./scripts/demo-stage3.ps1 -Step LaptopOrder       # HTTP 201
./scripts/demo-stage3.ps1 -Step LaptopCancel      # CANCELLED / ON_SALE
./scripts/demo-stage3.ps1 -Step LaptopBuyB        # HTTP 201，新 orderId / LOCKED
./scripts/demo-stage3.ps1 -Step Verify

# 可选：买家 B 确认笔记本成交
./scripts/demo-stage3.ps1 -Step LaptopCompleteB   # COMPLETED / SOLD
./scripts/demo-stage3.ps1 -Step Verify
```

下单步骤重复执行会沿用相同幂等键。`complete` / `cancel` 只允许一次成功，请勿把它们当作幂等接口重复操作。令牌过期后重新 Setup；完整重新演示时重新执行 Publish，会生成新的商品和下单键，历史订单保留。

## 核对 200 / 201 / 409 与历史重放

完成上面的 PowerShell 演示后，可执行以下命令查看实际响应。它们仅读取本机演示令牌用于请求，不输出令牌。辅助函数在状态码不符合预期时直接报错。

```powershell
. ./scripts/env.ps1
. ./scripts/stage3-http.ps1
$BaseUrl = 'http://127.0.0.1:8080'
$demo = Get-Content -Raw .local/run/stage3-demo-stage3.json | ConvertFrom-Json -AsHashtable

# 完成后同键重放：HTTP 200，原 phoneOrder.orderId，状态 COMPLETED
Invoke-MarketApi POST '/api/trade/orders' @{listingId=$demo.phone.listingId} $demo.buyera.accessToken $demo.phoneKey 200
# 同买家同键改为另一商品：409
Invoke-MarketApi POST '/api/trade/orders' @{listingId=$demo.laptop.listingId} $demo.buyera.accessToken $demo.phoneKey 409
# 另一买家抢购锁定或已售商品：409
Invoke-MarketApi POST '/api/trade/orders' @{listingId=$demo.laptop.listingId} $demo.buyera.accessToken 'another-laptop-attempt' 409
# 已完成订单再次取消 / 确认：409
Invoke-MarketApi POST "/api/trade/orders/$($demo.phoneOrder.orderId)/cancel" $null $demo.buyera.accessToken '' 409
Invoke-MarketApi POST "/api/trade/orders/$($demo.phoneOrder.orderId)/complete" $null $demo.buyera.accessToken '' 409
# 取消历史仍可重放：200、原取消订单号、CANCELLED；不会影响买家 B 的订单
Invoke-MarketApi POST '/api/trade/orders' @{listingId=$demo.laptop.listingId} $demo.buyera.accessToken $demo.laptopKeyA 200
$demo = $null
```

接口请求格式为 `{listingId}` 与 `Idempotency-Key` 请求头；发布格式为 `{category,catalogVersion,skuId,selections,title,description,priceFen}`，金额以整数分传输。`GET /api/trade/listings` 支持 `category`、`keyword`、`limit`、`offset`；详情为 `/api/trade/listings/{id}`；我的订单为 `GET /api/trade/orders`。不要向发布请求传 sellerId，卖家始终来自 JWT。

## 查看验收结果

```powershell
Get-Content docs/evidence/local/smoke-stage3.json
Get-Content docs/evidence/local/browser-stage3.json
Get-Content .local/tmp/stage3-db-tests.log -Tail 30
./scripts/check-source.ps1
```

以上 JSON 不含密码和令牌，可用于截取验收摘要；截图仍由你手动完成。原始证据目录、真实 `.env`、`.local/`、暂存及压缩包目录、根课程 PDF 均不入 Git 和交付包。
