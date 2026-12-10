# 拾闲 · 二手闲置交易平台

拾闲是一个面向同城面交的二手数码交易课程项目，支持手机、笔记本和平板。用户可以先在站内沟通并查看实拍图，再下单、约面交和确认成交。

## 功能总览

| 功能 | 如何使用 |
| --- | --- |
| 商品发布与管理 | 发布时可传最多四张实拍图。自己发布的商品在市场列表和详情里标记「我发布的」。从「我的闲置」按在售、已锁定、已售和已下架筛选，在售商品可改价、改描述或下架。 |
| 心愿清单 | 在商品卡片或详情点「加入心愿清单」，从导航进入清单查看或移除。商品下架后也会显示最新状态。清单只对当前账号可见。 |
| 交易前私信 | 买家在商品详情点「聊一聊」，卖家从右上角「消息」回复。双方可发送文字和照片，新消息会显示红点，读完全部未读会话后消失。 |
| 站内审核 | 消息送出前先检查银行卡号、微信号和二维码，再由 DeepSeek 审核文字及图片中的联系方式和站外交易引导。审核拒绝或暂不可用时，草稿保留供编辑重试。 |
| 下单与面交 | 下单后商品锁定 48 小时。双方在「我的订单」提议或确认时间、公共地点和备注，买家验机后确认成交。取消或到期未成交时，商品自动恢复在售。 |
| AI 辅助 | 发布页可生成文案、估价和自检。商品详情可按当前配置和成色获取参考价和验机要点，首页也有「AI 选机顾问」。 |

行情卡会显示来源、样本数和日期。当前参考价使用项目自带的模拟成交样本，平台内的在售数量和挂牌价来自站内商品。

## 启动与双端试用

在项目根目录复制 `.env.example` 为 `.env` 并填写本地数据库凭据。通过 Docker Compose 构建和启动，数据库初始化脚本会按顺序执行 V001–V007。项目默认入口是 `http://127.0.0.1:8080`。完整命令见 [部署与交接说明](HANDOVER.md)。

文字和照片私信需要给服务端配置支持图像理解的 `deepseek-flash`，并以 `-Online` 启动。发送前待审核的文字和图片会提交给 DeepSeek。请避免在聊天中上传个人联系方式和付款凭证。

1. 用电脑登录卖家账号，发布一件商品，打开「我的闲置」确认商品出现。
2. 用手机登录另一个买家账号，打开同一件商品，先加入「心愿清单」，再点「聊一聊」发送普通咨询。
3. 确认电脑右上角出现红点，打开会话回复一张实拍图，再检查红点是否消失以及手机是否收到图片。
4. 用虚构的联系方式验证拦截，然后从买家端下单，从订单页测试提议、确认面交和取消。

两台设备需要打开同一个可访问的应用入口。联调期间将数据库和内部服务保留在服务器内，并为浏览器提供 HTTPS 入口。

## 历史阶段记录

以下保留阶段 1–7 的构建和验收记录。文中的迁移数量、测试计数及镜像标签对应当时的版本。

## 阶段 6/7 入口

保留已有 `.env` 和数据库密码，新开 PowerShell 后先加载本机配置。此命令默认将模型密钥置空，并从忽略的 `.local/run/` 加载或生成 JWT/内部服务令牌；不要输出整个环境或完整 Compose 配置。

```powershell
. ./scripts/compose-env.ps1
docker compose -f compose.yaml -f compose.build.yaml build
docker compose up -d db
docker compose exec -T db bash /project-db/init.sh
docker compose up -d --no-build --wait --wait-timeout 180
docker compose ps
./scripts/test-stage67.ps1 -FreshProject
./scripts/smoke-agents.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Template -WithCompose
./scripts/seed-market.ps1 -CleanTestData -SeedListings   # 回归后一键清理测试脏数据并幂等初始化 42 件真实在售数码
```

### 干净演示市场初始化与脏数据清理（`scripts/seed-market.ps1`）

每次执行端到端回归（`test-stage67.ps1`、`smoke-agents.ps1`、`browser-stage3.mjs`）后，可执行以下命令一键恢复干净、丰富的在售数码首页（支持 PowerShell 5.1 与 PowerShell 7，完全幂等，重复执行不会产生重复商品）：

```powershell
./scripts/seed-market.ps1 -CleanTestData -SeedListings             # 精准清理测试脏数据并幂等上架 42 件真实在售数码
./scripts/seed-market.ps1 -CleanTestData -SeedListings -VerifyAudit # 额外对全部 42 件种子商品执行发布前合规自检
```

- **`-CleanTestData`**：精准清理自动化脚本前缀（`s67_%`、`ag7_%`、`ui_%`、`s45_%`、`s45live_%`、`s3_%`）及其遗留订单/测试商品，严格保留 `DatabaseIT` 持久化探针（`stage2-jdbc-user` / `stage2-jdbc-listing`）与人工自建账号。
- **`-SeedListings`**：经公开 HTTP 接口使用 4 个本地演示卖家（`lin_digital`、`chen_studio`、`zhou_tech`、`wu_campus`）幂等上架 **42 件**真实在售数码（手机 18 / 笔记本 14 / 平板 10，覆盖全部 3 品类 14 家厂商），挂牌价按 `mock-prices.csv` 分位搭配约 31% 超值捡漏（13 件）、50% 合理区间（21 件）、19% 略高于行情（8 件），全部 42/42 通过发布前合规自检（0 WARN）。

本次全量复验（2026-12-09 16:24–16:34 +08:00）：在三品类字典 `2026.12.08-v2`（3 品类 / 60 SKU / 31 字段 / 143 选项）、增量迁移 `V001–V004`（共 4 份迁移）与 **3594 条**模拟行情样本的基础上，完成卖家侧两大 Agent 深化（**多风格草稿与发布前合规自检** + **多工具行情诊断与三档定价策略**）、买家侧 **AI 选机与验机比价顾问 Agent**（新增手写笔/键盘配件偏好加权）、首页分页总在售件数（`GET /api/trade/listings` 增量返回 `total`）以及幂等市场初始化脚本 `scripts/seed-market.ps1` 的全量镜像重建与回归复验。所有 AI Agent 严格限定为 `ai` 服务只读编排 `trade` 内部只读工具，严守“**写操作不经过 Agent、停服可降级**”边界（`/internal/market/search`、`/internal/quotes/factors`、`/internal/market/comp`、`/internal/catalog/summary` 经公开入口 `http://127.0.0.1:8080` 一律返回 `404`）。重建四个 `linux/amd64` 应用镜像后五个容器全部 `healthy`；`check-source.ps1`（含 `generate-catalog-sql.mjs --check`、`generate-mock-prices.mjs --check` 与 4 份脚本 LF/BOM）通过；Maven `clean verify` **174 项**单测（common 5 / identity 4 / trade 93 / ai 72）0 失败；Vue 单测 **28 项**与生产构建（CSS 53.12 kB / JS 148.00 kB）通过；Playwright 浏览器端到端回归 **39 项**（阶段 1/2 12 项、阶段 3 17 项、阶段 4/5 含买家顾问抽屉 10 项）全部通过；`test-stage67.ps1 -FreshProject` 全通过（主项目五场景 **166 项**、固定 HTTP 模型超时注入 `904 ms` / 5 跳关联日志、独立空卷项目 `idle-market-verify-e55bf220` 17 项结构/4 迁移初始化/清理检查 + **84 项**公开入口检查）；新增 AI Agent 端到端与停服隔离验收 `smoke-agents.ps1` **53 项**全部通过（留存脱敏证据 `docs/evidence/local/stage7-agents.json`）；回归后执行 `seed-market.ps1 -CleanTestData -SeedListings -VerifyAudit` 清理遗留测试订单 111 笔、测试商品 145 件、测试账号 87 个，并幂等上架 42 件真实在售数码（42/42 合规自检 0 WARN，重复执行 0 新增 / 42 跳过）。评估指标、三大 Agent 编排架构图、优化说明与阶段 8 待人工补录清单见 [阶段 6/7 架构评估](docs/architecture-evaluation-stage67.md)，完整构建、模式切换和取证命令见 [操作手册](docs/manual-stage67.md)。本地镜像使用 `idle-market/{服务}:local-stage67`，后续冻结版本时调整 `IMAGE_PREFIX` 和 `RELEASE_TAG`。

### 三大 AI Agent 场景与只读编排边界

```mermaid
flowchart LR
    Browser["浏览器 127.0.0.1:8080"] --> Web["web (Nginx + Vue 3)"]
    Web -->|"/api/auth/*"| Identity["identity (18081)"]
    Web -->|"/api/trade/* 写操作与降级直连"| Trade["trade (18082)"]
    Web -->|"/api/ai/* 只读 Agent 入口"| AI["ai (18083)"]

    subgraph Agents["ai 服务三大只读 Agent 场景"]
        A1["1. 多风格草稿 & 发布前合规自检 (/api/ai/drafts, /api/ai/drafts/audit)"]
        A2["2. 多工具行情诊断 & 三档定价策略 (/api/ai/quotes)"]
        A3["3. 买家 AI 选机 & 验机比价顾问 (/api/ai/advisor)"]
    end

    AI --> A1
    AI --> A2
    AI --> A3

    A1 -->|"只读: /internal/facts, /internal/quotes"| Trade
    A2 -->|"只读: /internal/facts, /internal/quotes, /internal/quotes/factors, /internal/market/comp"| Trade
    A3 -->|"只读: /internal/catalog/summary, /internal/market/search, /internal/quotes, /internal/quotes/factors"| Trade
    AI -->|"身份核验 HTTP"| Identity
    AI -.->|"可选 HTTPS (默认离线置空)"| DeepSeek["DeepSeek API"]
    Trade -->|"身份核验 HTTP"| Identity

    subgraph DB["共享 openGauss 实例 (按 schema/账号隔离)"]
        IdentitySchema["identity schema (identity_app)"]
        TradeSchema["trade schema (trade_app)"]
    end
    Identity --> IdentitySchema
    Trade --> TradeSchema
```

- **写操作不经过 Agent**：商品发布、锁单下单、确认成交与取消均只经 `/api/trade/*` 进入 `trade` 本地事务；`ai` 服务不持有任何数据库账号，仅通过内部令牌调用 `trade` 只读接口。
- **停服可降级**：当 `ai` 容器停止或外部模型不可用时，Nginx 对 `/api/ai/*` 返回清晰 `503 AI_UNAVAILABLE`；前端自动回退至 `trade` 确定性接口（`/api/trade/drafts/template`、`/api/trade/drafts/audit`、`/api/trade/quotes`），逛逛/详情/发布/下单/成交零受影响。

下方保留阶段 1–5 的历史说明与宿主机调试入口。当前使用上方 Compose 模式；如确需切回 `start-local.ps1`，先执行 `docker compose stop web identity trade ai`，释放 8080，保留 db 与卷。宿主机调试使用独立的 `web/nginx.local.conf`。

## 阶段 4/5 入口

模拟样本固定为 `data/mock-prices.csv`（由 `scripts/generate-mock-prices.mjs` 确定性生成并校验，当前 **3594 条**，全量覆盖手机/笔记本/平板 3 品类 60 SKU × 3 成色 × 4 瑕疵组共 720 组：其中 718 组各 5 条完整可报价，含 4 组回归基线，另保留 2 组 2 条低样本边界场景），元数据固定快照 `2026-12-06`、版本 `2026.12.06-v1`、来源 `SIMULATED`。trade 启动时将镜像内只读打包的 `mock-prices.csv` 幂等导入独立只读内存存储，持久源为该只读 CSV（`V001__service_tables.sql` 中的 `trade.mock_samples` 为预留表，保留表结构以保障历史迁移校验和一致）；统计完全不读写真实订单表。手机、笔记本与平板的选项校验和事实解析仍归 trade，ai 只经 HTTP 访问。文案通过严格事实校验后显示“AI 生成草稿”，异常则显示“模板草稿”；价格卡数值始终来自 trade。

```powershell
. ./scripts/env.ps1
./scripts/test-stage45.ps1             # 固定 HTTP 模型替身、Vue 单测/构建、浏览器与源码检查
./scripts/start-local.ps1 -OfflineAi   # 强制不使用真实外部密钥；旧进程已运行时先 stop-local
./scripts/smoke-stage45.ps1 -CheckOfflineAi
```

真实密钥填写、手机与笔记本各一次联网场景、只停 ai 的完整命令见 [阶段 4/5 人工验收](docs/manual-stage45.md)。详细契约、统计口径、真实联调中发现的问题及复验记录见 [阶段 4/5 验收记录](docs/acceptance-stage45.md)。密钥保存在被忽略的本机 `.env`，样例配置不含真实密钥。

## 阶段 3 入口

已接入 BCrypt 注册登录、带期限 JWT、共用的验签与身份检查、商品发布/详情/检索、事务下单与幂等重放、确认成交/取消，以及对应 Vue 页面。`services/common` 为普通共享库，三个微服务边界不变；trade/ai 只经 identity 的 HTTP 接口核验账号，业务数据库分别使用独立账号。新增 V003 约束与索引，V001/V002 保持原始校验和。

启动前执行 `. ./scripts/runtime-env.ps1` 可为手动运行的 Java 进程加载数据库与 JWT 配置；`start-local.ps1` 会自动加载。JWT 密钥未在 `.env` 设置时，在忽略的 `.local/run/jwt.secret` 中自动生成并保留本机随机密钥，默认令牌有效期 2 小时。无需任何外部 API Key。

```powershell
. ./scripts/compose-env.ps1
docker compose up -d db
docker compose exec -T db bash /project-db/init.sh
./scripts/start-local.ps1 -Build
./scripts/smoke-stage3.ps1
npm.cmd --prefix web run test:browser:stage3
./scripts/demo-stage3.ps1 -Step Setup
```

完整分步命令、三个演示账号和截图位置见 [阶段 3 人工实测手册](docs/manual-stage3.md)，实现与测试记录见 [阶段 3 验收记录](docs/acceptance-stage3.md)。下文保留阶段 1/2 的工具链及历史验收记录；当前版本包含 V001–V007，历史验收计数以对应阶段为准。

项目根目录：`idle-market-dev/`。以根目录 `AGENTS.md` 和本次阶段要求为协作约束；实施方案第 2、3 页用于本阶段设计参考。

## 工具链实测

2026-12-07，Windows 11 / PowerShell 7.6.9。以下为执行命令所得版本，并非最低版本要求。

| 命令 / 组件 | 实测结果 |
| --- | --- |
| `docker version` Client | 29.9.2，API 1.56，windows/amd64 |
| `docker version` Server | Engine 29.9.2，API 1.56；Docker Desktop 4.98.0 (245422) |
| `docker compose version` | v5.6.1 |
| `docker info --format '{{.OSType}}'` | `linux`；服务端架构 amd64 |
| `git --version` | 2.56.0.windows.4 |
| `java -version` | Oracle JDK 21.0.12，build 21.0.12+7-LTS-205 |
| `node --version` | v24.22.3 |
| `npm.cmd --version` | 11.6.2，项目 `.local/tools` 内安装 |
| `mvnw.cmd -version` | Apache Maven 3.9.11；Wrapper 3.3.4，发行包 SHA-256 已锁定 |
| 后端依赖 | Spring Boot 3.5.16；openGauss JDBC 7.0.0-RC3-og |
| 前端依赖 | Vue 3.5.47、Vite 7.3.8、Vue 插件 6.0.2，含 `package-lock.json` |
| 数据库实际查询 | openGauss 7.0.0-RC3，build 01b7e318，64-bit |
| Nginx / 浏览器验收 | Nginx 1.28.0 alpine；本机 Microsoft Edge 158.0.4370.61 |

系统 PATH 原先指向不可用的 Oracle `javapath` 启动器；实际使用已存在的 `D:\JAVA_JDK`，未修改全局 PATH。新 PowerShell 必须先加载下方项目环境；换电脑时先将 `$env:JAVA_HOME` 指向当地 JDK 21。

数据库锁定为官方 `opengauss/opengauss-server:7.0.0-RC3.B025-amd64-openEuler22.03`，摘要 `sha256:fb96626a24a0a5778f5566e361372c20567dad8f60159357a8425cb2f17d3511`。这是已实际验收的 **RC 构建**。Nginx 同时锁定标签和摘要；所有容器显式使用 `linux/amd64`。

## 初始化与启动

以下命令在 PowerShell 7 中执行。每次新开窗口先进入项目并加载环境；临时目录、npm、Maven 缓存均落在 `.local/`，不修改 Docker 全局设置。

```powershell
# 在 PowerShell 中进入项目根目录
. ./scripts/env.ps1
./scripts/toolchain.ps1
```

本次验收已在忽略的 `.env` 中生成三个独立的、一次性本地数据库密码。新环境先复制样例，人工将三个占位值替换为各不相同的 16–32 位专用密码（含大小写、数字及样例允许的特殊字符），不需任何真实 API Key。不要覆盖已有 `.env`；已有命名卷保留原账号密码，修改 `.env` 不会自动轮换数据库密码。

```powershell
# 仅新环境首次执行；已有 .env 时跳过
if (-not (Test-Path -LiteralPath .env)) { Copy-Item .env.example .env }
# 用编辑器填写 GS_PASSWORD、IDENTITY_DB_PASSWORD、TRADE_DB_PASSWORD
. ./scripts/compose-env.ps1
docker compose up -d db
docker compose exec -T db bash /project-db/init.sh
docker compose exec -T db bash /project-db/init.sh
```

```powershell
./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" clean verify
npm.cmd --prefix web ci
npm.cmd --prefix web test
npm.cmd --prefix web run build
./scripts/start-local.ps1
Start-Process 'http://127.0.0.1:8080'
```

`start-local.ps1 -Build` 会先停止本项目的旧 Java/Nginx，再合并构建和启动，避免 Windows JAR 文件占用。它以隐藏窗口启动 Java 进程（18081/18082/18083），在 `.local/run/` 留存日志与 PID，并用固定版本的 Nginx 容器映射 `127.0.0.1:8080`。本阶段 Nginx 通过 Docker Desktop 的 `host.docker.internal` 访问宿主机 Java；开发用 `vite.config.js` 也保留对应代理，但正式验收使用 8080 的静态构建。阶段 6 会改用 Compose 应用服务名。

可分别独立启动服务（每条命令单独开一个已加载环境的窗口）：

```powershell
. ./scripts/runtime-env.ps1  # 每个独立窗口均先执行，加载本机数据库和 JWT 配置
java -jar services/identity/target/identity-0.1.0-SNAPSHOT.jar
java -jar services/trade/target/trade-0.1.0-SNAPSHOT.jar
java -jar services/ai/target/ai-0.1.0-SNAPSHOT.jar
```

停止本地 Java 与 Nginx：`./scripts/stop-local.ps1`。停止数据库且保留命名卷：`docker compose stop db`。不要在持久化验收时删除命名卷。

## 数据库与迁移验收

`db/init.sh` 以 omm 执行，最多轮询 120 次等待实际 SQL 查询就绪，通过文件锁串行迁移，按三位版本号排序执行。迁移 SQL 和版本登记在同一事务，错误立即返回非零；已应用 SQL 的 SHA-256 改变则拒绝继续。历史迁移成功后不得编辑，新增字典或表结构应使用新迁移。

| 账号 | 业务 schema | 用途 |
| --- | --- | --- |
| `identity_app` | `identity` | `users`，密码仅保存散列 |
| `trade_app` | `trade` | SKU、字段、选项、适用关系、互斥关系、商品、订单（`trade.mock_samples` 为预留表以维持历史迁移校验和一致，模拟定价持久源为镜像内只读 `mock-prices.csv`） |
| `omm` | `project_meta` | 仅管理初始化与迁移登记 |

业务表由对应账号拥有；撤销 PUBLIC 和另一服务的 schema 权限。`seller_id` / `buyer_id` 是跨服务 ID，不设指向 identity 的数据库外键；服务间取用户信息走 HTTP。金额列为 `BIGINT ..._fen`，禁止非正数。阶段 3 已接入商品选项 ID、标签快照、字典版本与完整账号交易逻辑。

```powershell
./scripts/test-db.ps1                 # 真实 JDBC 读写及权限验证
./scripts/verify-db.ps1               # 两次 init → JDBC → 重启 → 指纹比较 → 不补种复查
```

实测：2 次 init 的迁移/字典计数一致；重启前后测试用户、商品行及创建时间一致；数据库健康恢复约 7.32 秒。5 项 JDBC 集成测试通过，两个业务账号对另一 schema 的 SELECT / INSERT / CREATE 均被 SQLSTATE `42501` 拒绝。重启后的复查不会重新插入持久化探针。

| 对象 | 重复 init 后 / 重启后 |
| --- | ---: |
| 迁移 / 字典版本 / 品类 | 2 / 1 / 2 |
| SKU / 字段 / 选项 | 8 / 18 / 57 |
| 字段适用 SKU / 选项适用 SKU / 互斥关系 | 72 / 184 / 12 |
| 测试用户 / 测试商品 | 1 / 1 |

## 字典与前后端校验验收

当前字典版本已升级至 `2026.12.08-v2`（`data/catalog.json` 为规则源，保留历史 V002 数据与外键不删除，增量写入 `db/migrations/V004__catalog_v2.sql`）：覆盖 **3 个品类（`phone` 手机 / `laptop` 笔记本 / `pad` 平板）、60 个 SKU、31 个字段、143 个选项**。手机涵盖 Apple / Google / 华为 / 荣耀 / 小米 / vivo / OPPO 7 家主品牌（26 SKU，含运行内存 RAM 与存储容量）；笔记本涵盖 Apple / 联想 / 华硕 / 惠普 / 戴尔 5 家品牌及主力子品牌（22 SKU，含 CPU 与独立/集成显卡 GPU）；平板涵盖 Apple / 华为 2 家品牌（12 SKU，含芯片、内存、存储与网络版本）。仅列平台支持配置，不代表厂商完整配置。每个字段、选项、SKU、互斥组有稳定 ID；字段与选项明确列出适用 SKU，支持单选、多选和必选约束。维修、电池、键盘状态可选未知，三品类瑕疵与配件分别定义排他选项。

`scripts/generate-catalog-sql.mjs` 从 JSON 生成兼容 openGauss 的增量迁移 `db/migrations/V004__catalog_v2.sql`，`--check` 检查源与 V004 迁移一致。Maven 将同一 JSON 打入 trade 可执行 JAR 的 `BOOT-INF/classes/catalog.json`，后续镜像直接复用该产物。页面从 API 读取规则，未硬编码第二套选项。

| 方法 / 路径 | 结果 |
| --- | --- |
| `GET /api/auth/health`、`/api/trade/health`、`/api/ai/health` | 仅返回 `{"status":"UP"}` |
| `GET /api/trade/catalog?category=phone`、`laptop` 或 `pad` | 200，版本、字段、选项、SKU、互斥组 |
| `POST /api/trade/catalog/validate` | 合法 200；字段或组合错误 422；非法 JSON 400 |

校验请求：`{category, catalogVersion, skuId, selections}`，其中 `selections` 的键是字段 ID，值统一是选项 ID 数组。单选数组长度最多为 1。错误返回 `errors[]`，每项有 `field`、`code`、`message`、`allowedValues[{id,label}]`。拒绝跨品类 SKU/字段/选项、不支持的配置、重复选项、互斥组合和过期字典版本。

表单切换品类时立即清空原选项；切换品牌、型号或配置后清理不兼容的后续配置。主按钮先执行前端校验，通过后再请求后端；“直接检查后端”可观察缺项 422 与可补选值。手机、笔记本完整表单均已通过真实后端校验。

```powershell
./scripts/smoke-stage12.ps1
npm.cmd --prefix web run test:browser   # 使用本机 Microsoft Edge，仅 DOM 检查，不截图/录屏
./scripts/check-source.ps1
```

实测结果：**21 项后端单测、5 项 JDBC 集成测试、8 项前端单测、22 项 HTTP 检查、11 项浏览器检查全部通过**。`npm ci` 和 Vite 生产构建成功；跨品类非法组合经 Nginx 被明确拒绝为 HTTP 422。初始化时的 Vue/Vite 依赖告警已通过同主版本升级处理，**当前 npm audit 共 0 项告警**；结果见 `.local/tmp/npm-audit-final.json`。

## 目录、验收记录与人工证据

```text
软件体系架构-大作业/
├─ AGENTS.md                     项目约束
├─ README.md                     工具链、启动和验收入口
├─ pom.xml / mvnw / mvnw.cmd      三个服务和 common 共享库聚合、固定版本 Wrapper
├─ .mvn/                         JVM、仓库与 Wrapper 配置
├─ .gitattributes                .sh / mvnw 强制 LF
├─ .gitignore / .dockerignore     凭据、缓存、证据原件和交付暂存排除
├─ .env.example                  脱敏配置样例
├─ compose.yaml                  五服务镜像编排、SQL 就绪、命名卷、统一入口
├─ compose.build.yaml            仅四应用的 build 与 platform
├─ services/
│  ├─ identity/src/              账号、BCrypt、JWT、独立 JDBC 与测试
│  ├─ trade/src/                 字典、商品、事务订单、状态机与测试
│  ├─ ai/src/                    HTTPS 模型调用、草稿校验、只读 Agent、脱敏追踪与测试
│  └─ common/src/                JWT、HTTP 身份核验、服务令牌、requestId 与 HTTP 契约
├─ web/
│  ├─ src/                       Vue 完整表单、纯状态函数与单测
│  ├─ Dockerfile                 Vue 构建与 Nginx 运行时
│  ├─ nginx.conf / proxy_params  Compose 服务名、动态 DNS、AI 故障提示
│  ├─ nginx.local.conf           历史宿主机调试入口
│  ├─ package.json / package-lock.json
│  └─ vite.config.js / index.html
├─ db/                           init.sh、counts.sql、migrations/V001–V007
├─ data/                         带版本固定选项、模拟样本 CSV 与固定快照元数据
├─ scripts/                      环境、启停、构建验收、字典 SQL 生成
├─ docs/
│  ├─ acceptance-stage12.md      详细实测、故障修复记录与完整源码树
│  ├─ evidence/README.md         人工截图操作清单
│  └─ evidence/local/            本机原始证据（忽略）
├─ .local/                       工具、缓存、日志、临时文件（忽略）
├─ stage/ / dist/ / verify/      交付阶段预建目录（忽略）
└─ 根目录课程 PDF                参考原件（忽略）
```

完整结果见 [阶段验收记录](docs/acceptance-stage12.md)，人工截图顺序见 [证据清单](docs/evidence/README.md)。截图、录屏由本人执行并存入 `docs/evidence/local/`，未自动采集任何页面截图。该目录整体不入 Git / Docker 上下文；后续交付仅挑选经过人工脱敏的材料放在单独目录。

本项目已初始化本地 Git，未提交、推送或创建交付压缩包；`.env`、`.local/`、`stage/`、`dist/`、`verify/`、证据原件和根目录 PDF 均被排除。

参考：[openGauss 官方容器说明](https://docs.opengauss.org/en/docs/latest/installation_guide/installing_the_container_image.html)、[JDBC -og 发行包](https://central.sonatype.com/artifact/org.opengauss/opengauss-jdbc/7.0.0-RC3-og)、[Vite 运行环境要求](https://vite.dev/guide/)。
