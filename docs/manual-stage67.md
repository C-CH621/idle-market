# 阶段 6/7 构建、回归与人工取证

执行位置为项目根目录，使用 PowerShell 7、Docker Desktop Linux 引擎。保留已有 `.env` 与卷；新机器先从 `.env.example` 建立本机 `.env`，人工填写三个专用数据库密码。JWT 与内部服务令牌可由脚本在忽略目录生成。真实 API Key、截图、录屏和断网操作由本人完成；本轮自动测试没有使用真实模型。

## 完整构建与启动

```powershell
# 在 PowerShell 中进入项目根目录
. ./scripts/compose-env.ps1
# 仅首次从历史宿主机 Java/Nginx 模式切换时需要
./scripts/stop-local.ps1
./mvnw.cmd "-Dmaven.repo.local=$projectRoot/.local/m2" clean verify
if ($LASTEXITCODE -ne 0) { throw 'Maven verify failed' }
npm.cmd --prefix web ci
if ($LASTEXITCODE -ne 0) { throw 'npm ci failed' }
npm.cmd --prefix web test
if ($LASTEXITCODE -ne 0) { throw 'Web tests failed' }
npm.cmd --prefix web run build
if ($LASTEXITCODE -ne 0) { throw 'Web build failed' }
docker compose -f compose.yaml -f compose.build.yaml build
if ($LASTEXITCODE -ne 0) { throw 'Container build failed' }
docker compose up -d db
if ($LASTEXITCODE -ne 0) { throw 'Database start failed' }
docker compose exec -T db bash /project-db/init.sh
if ($LASTEXITCODE -ne 0) { throw 'Database initialization failed' }
docker compose up -d --no-build --wait --wait-timeout 180
if ($LASTEXITCODE -ne 0) { throw 'Stack readiness failed' }
docker compose ps
```

`compose-env.ps1` 默认清空进程中的模型密钥，实际启停命令才会将配置应用到容器。`db` 就绪只表示 SQL 查询成功，初次部署仍必须先执行 `init.sh` 再启动应用。更换 `-p` 会创建项目自己的网络和命名卷，不复用主项目数据。数据库端口默认仅绑定 `127.0.0.1:15432`；Java 容器不发布宿主机端口。

## 自动回归

```powershell
# 已构建的五容器：五场景 + 固定 HTTP 模型超时注入 + 空卷部署验证 + 源码检查
./scripts/test-stage67.ps1 -FreshProject

# 单独执行五场景；模板模式会先将 ai 应用为空密钥配置
./scripts/smoke.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Template -WithCompose

# 只测公开接口，支持远端地址；模板模式直接走 trade，不会访问模型
./scripts/smoke.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Template -ConcurrencyRounds 3 -EvidenceName stage7-http-only

# 只检查 Compose；加 -FreshProject 还会用 18080/25432 和独立新卷复验
./scripts/verify-compose.ps1 -FreshProject
```

每次运行生成随机新账号，每轮竞争单独发布一个新商品，另备一个商品测试同键异载荷。账号密码、JWT 和服务令牌只在内存使用；证据保存 requestId、状态码、期望值、实测值、耗时、测试商品/订单 ID 和状态。脚本在失败时写入 `passed=false` 与失败原因，并以异常停止。故障测试使用 `finally` 恢复 ai。

完整套件会停止/启动 ai，重启 db/trade，并保留主项目交易数据。空卷复验创建随机的 `idle-market-verify-*` 项目，证明初始化前业务 schema 数量为 0，应用三份迁移后仅靠镜像运行；完成后清理该专用项目和卷。主项目卷不会被该脚本删除。

## 固定 HTTP 模型超时与日志关联

超时注入仅存在于测试代码：模型 HTTP 替身延迟 1800 ms，生产 `DeepSeekClient` 的测试实例超时设为 700 ms，验证经 Spring API 返回 `MODEL_TIMEOUT / STATISTICS`，仍为 170000 分；同时检查事实、模型请求、统计回退的三个 HTTP 请求使用相同 requestId，日志包含 `facts_resolved`、`model_request`、`quote_result`、`ai_result`。这项测试使用 trade HTTP 替身，不宣称向真实模型或生产 Compose 注入超时。另有响应头已成功而正文停滞的 200 ms 截止测试。

```powershell
. ./scripts/compose-env.ps1
./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" -pl services/ai -am '-Dtest=AiApiTest#firstModelTimeoutFallsBackToOriginalStatistics,DeepSeekTimeoutTest' '-Dsurefire.failIfNoSpecifiedTests=false' test
Get-Content docs/evidence/local/stage7-model-timeout.json
Get-Content docs/evidence/local/stage7-timeout-request-trace.log
```

上方单独 Maven 命令会重新测试；两个 JSON/日志文件由完整套件提取保存。若只为截图，可直接读取本轮已保存文件。

## 人工真实联网验收

由本人编辑 `.env`，保留现有数据库/JWT 配置。占位示例：

```dotenv
DEEPSEEK_API_KEY=REPLACE_WITH_YOUR_OWN_KEY
DEEPSEEK_MODEL=deepseek-flash
DEEPSEEK_TIMEOUT_MS=8000
```

替换真实密钥后，由本人执行以下命令。只有 ai 接收密钥；不要打印 `.env`、完整环境或完整 `docker compose config`。此流程可能产生模型费用，两品类各一次草稿和 Agent，最多 6 次模型请求，无自动重试。若返回模板或统计降级，脚本判联网失败并保存原因，不会将其计为真实 AI 成功。

```powershell
. ./scripts/compose-env.ps1 -Online
docker compose up -d --no-build --force-recreate --wait ai
# 人工验证停服、恢复后再进行真实调用
docker compose stop ai
docker compose start ai
docker compose up -d --no-build --wait --wait-timeout 120 ai
./scripts/smoke.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Online -ConcurrencyRounds 1 -EvidenceName stage7-online
# 只查看脱敏结果和指定 requestId 的日志
Get-Content docs/evidence/local/stage7-online.json
$requestId = 'REPLACE_WITH_A_REQUEST_ID_FROM_THE_REDACTED_JSON'
docker compose logs --no-color --tail 300 ai trade | Select-String -SimpleMatch $requestId

# 完成后恢复默认模板模式，保留 .env 中的本机配置
. ./scripts/compose-env.ps1
docker compose up -d --no-build --force-recreate --wait ai
```

`Online` 请求的两类草稿必须为 `AI`、两类定价必须为 `AI_TOOL`，价格卡仍来自 `SIMULATED` 样本。上线模型及其可用性由本人的本次联网记录证明；阶段 4/5 的历史成功记录不能替代它。

## 人工截图和录像

全部保存到 `docs/evidence/local/`，采集前隐藏密钥编辑器、密码、JWT 与 Authorization 请求头。以下文件尚未自动生成。

脚本账号的随机密码不会落盘；界面取证请在页面另注册自己的本机演示卖家和买家，用不同浏览器会话切换身份。

| 建议文件 | 应展示的内容 |
| --- | --- |
| `stage6-build-images-health.png` | 四个应用镜像标签、构建成功、`docker compose ps` 五个 healthy、web 绑定 127.0.0.1:8080 |
| `stage7-phone-form-quote.png` | iPhone 13/128 GB、维修未知、边框磕碰、数据线；草稿来源；“模拟样本”、1700 元、1650–1750 元、5 条、快照与版本 |
| `stage7-laptop-form-quote.png` | MacBook Air M1/8 GB/256 GB、键盘未知；草稿来源；3000 元、2800–3200 元、5 条和模拟标识 |
| `stage7-completed-orders.png` | 切换对应买家后，两类订单 COMPLETED 与商品 SOLD |
| `stage7-input-permission.png` | 切换品类旧选项清空、422 字段/可选值、401、B 越权 403 后 A 订单仍 PENDING |
| `stage7-concurrency.png` | 脱敏 JSON/终端：每轮 201+409、有效订单数 1、重放 200 同单号、异载荷 409 |
| `stage7-ai-down-manual.png` | `docker compose stop ai` 后，页面显示模板/直接统计，手动改价发布并下单成功；随后 `docker compose start ai` |
| `stage7-timeout-trace.png` | 超时 JSON 的 requestId、MODEL_TIMEOUT、耗时，以及同编号的四种事件日志 |
| `stage7-restart-persistence.png` | 重复导入仍 17 条；重启前后订单、字典版本、固定报价与恢复耗时一致 |
| `stage7-online-ai.png` | 本人联网后 AI/AI_TOOL 来源、thinking=disabled 日志与模拟价格；隐藏真实密钥 |
| `stage6-build-and-stage7-trades.mp4` | 从构建前开始录制，展示五容器、手机和笔记本完整交易及买家切换 |
| `stage7-failure-and-recovery.mp4` | ai 停服、模板/手动交易、恢复，最后展示超时和 db/trade 重启证据 |

本轮使用本地测试标签 `local-stage67`；阶段 8 冻结发布版本后再录制最终交付版构建。证据原件整个目录被 Git 与 Docker 上下文排除，后续封包须先逐项脱敏并按交付要求选取。
