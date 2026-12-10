# 阶段 6/7 架构评估记录（本机实测草稿）

2026-12-09 16:34（Asia/Shanghai，首页分页总数优化、幂等演示市场初始化与脏数据清理及全量容器回归复验更新）。阶段 6 的四应用镜像、双 Compose 和五容器联调已通过；在三品类字典 `2026.12.08-v2`（3 品类 / 60 SKU / 31 字段 / 143 选项）、增量迁移 `V004__catalog_v2.sql`（保留 V001–V003 校验和与外键）与 **3594 条**模拟行情样本基础上，完成**卖家侧多风格草稿与发布前合规自检**、**卖家侧多工具行情诊断与三档定价策略**、**买家侧 AI 选机与验机比价顾问 Agent**（含手写笔/键盘配件偏好加权）、**首页分页总在售件数展示**（`GET /api/trade/listings` 增量返回 `total`）以及幂等脏数据清理与 42 件真实在售数码初始化脚本 `scripts/seed-market.ps1`，并在重建四个 `linux/amd64` 镜像后执行全套零退化与新增 Agent 端到端回归：源码卫生 `check-source.ps1` 通过、Maven `clean verify` **174 项**单测（common 5 / identity 4 / trade 93 / ai 72）、Vue 单测 **28 项**与生产构建（CSS 53.12 kB / JS 148.00 kB）通过、Playwright 浏览器三套回归 **39 项**（12+17+10）、`test-stage67.ps1 -FreshProject`（主项目五场景 **166 项**、固定 HTTP 模型超时注入 `904 ms` / 5 跳日志关联、独立空卷项目 `idle-market-verify-e55bf220` 17 项结构/4 迁移/清理检查 + **84 项**公开入口检查）以及新 Agent 端到端与停服隔离验收 `smoke-agents.ps1` **53 项**全部通过（前序真实 openGauss JDBC 集成测试 20 项及阶段 1/2/4/5 历史回归基线保持完好）。回归后执行 `./scripts/seed-market.ps1 -CleanTestData -SeedListings -VerifyAudit` 精准清理测试订单 111 笔、测试商品 145 件、测试账号 87 个（完整保留 `stage2-jdbc-user` 与 `stage2-jdbc-listing` 持久化探针），并幂等上架 **42 件**覆盖 3 品类 14 厂商的真实在售数码（42/42 发布前合规自检 0 WARN）。本轮真实 DeepSeek Online 联网演示、新版三品类与三大 Agent UI 界面截图及录屏按 `AGENTS.md` 留给本人人工补录，尚不计入完成项。命令和人工清单见 [操作手册](manual-stage67.md)。

## 环境、版本与起始状态

| 项目 | 实测配置 |
| --- | --- |
| 根目录 | `idle-market-dev/` |
| 宿主机 | Windows 11、PowerShell 7.6.9、Git 2.56.0.windows.4 |
| 容器引擎 | Docker Desktop 4.98.0 (245422)，Client/Engine 29.9.2，Compose v5.6.1，Linux/amd64 |
| 宿主构建 | Oracle JDK 21.0.12、Maven Wrapper 3.9.11、Node v24.22.3、npm 11.6.2 |
| 应用运行时 | Temurin JRE 21.0.13.1+2；Nginx 1.28.0 alpine |
| Java/Vue | Spring Boot 3.5.16、openGauss JDBC 7.0.0-RC3-og；Vue 3.5.47、Vite 7.3.8 |
| 数据库 | SQL 查询为 openGauss 7.0.0-RC3 build 01b7e318；使用既有标签及固定 SHA-256 摘要 |
| 应用镜像 | `idle-market/{web,identity,trade,ai}:local-stage67`，四者实际均为 linux/amd64 |
| 公开入口 | `127.0.0.1:8080`；数据库调试端口仅 `127.0.0.1:15432`；Java 不发布宿主端口 |
| 字典 | `2026.12.08-v2`，3 品类（phone/laptop/pad）、60 SKU、31 字段、143 选项；数据库经 V001–V004 增量迁移保留 2 个版本、68 SKU（含 8 条 V002 历史行）、31 字段、153 选项 |
| 模拟样本 | `2026.12.06-v1`，固定快照 `2026-12-06`，**3594 条**（覆盖全 3 品类 60 SKU × 3 成色 × 4 瑕疵组共 720 组：718 组各 5 条 + 2 组 2 条低样本边界），来源 `SIMULATED`（由 `scripts/generate-mock-prices.mjs` 确定性生成；持久源为镜像内只读 `mock-prices.csv`；`trade.mock_samples` 为预留表，保持 V001–V003 既定迁移校验和一致） |
| 模型模式 | 自动验收为空密钥；配置模型名 `deepseek-flash`，未进行本轮真实模型调用 |

开始时磁盘上已有阶段 1–5 的代码和验收材料；db 已健康运行，8080 由旧 Nginx 容器映射，三个 Java 服务运行在宿主机。保留原 db 和命名卷，只停止项目脚本记录且核对归属的旧应用进程/入口容器，再切换到 Compose。没有修改全局 Docker 设置。

本窗口 `git log` 显示 master 尚无提交，`git status` 将源码显示为未跟踪，与“此前已提交”的口述状态不一致。本轮保留该状态，没有创建提交、推送或交付包；后续冻结版本前需核对 Git 基线。

## 编排与构建结果

| 检查 | 操作与预期 | 实测与结论 |
| --- | --- | --- |
| Java 实际构建 | 根 `mvnw.cmd ... clean verify`（及历史 `test-db.ps1` JDBC 基线） | **174 项单测**（common 5 / identity 4 / trade 93 / ai 72，含列表分页总数 `total`、全 720 组模拟行情覆盖、多风格草稿与合规自检、多工具定价分析及买家选机顾问配件加权单测），0 失败/错误/跳过，BUILD SUCCESS；历史 JDBC 集成测试 20 项基线完好 |
| Vue 实际构建 | `npm test`、`npm run build`（镜像内含 `npm ci`） | **28 项单测**全部通过（含三风格辅助、价格洞察胶囊与买家顾问降级单测），Vite 生产静态文件构建成功（CSS 53.12 kB / JS 148.00 kB） |
| 容器实际构建 | 双 Compose `build`，四个独立多阶段 Dockerfile | 四镜像重建成功且平台均为 `linux/amd64`；构建阶段执行各模块测试；Java 运行镜像仅保留 JRE/JAR/健康脚本，web 使用 Nginx 托管构建产物 |
| 网关加固与内部接口隔离 | 抽检 `/healthz`、`/api/trade/catalog`（gzip）、401 链路追踪及全部新增 `/internal/*` 路径 | 响应头均带 `X-Request-Id` 与安全头；`/internal/samples`、`/internal/market/search`、`/internal/quotes/factors`、`/internal/market/comp`、`/internal/catalog/summary` 经公开入口 `http://127.0.0.1:8080` 访问一律返回 `404` |
| trade 数据打包 | 检查运行容器中的 `/app/app.jar` | `BOOT-INF/classes/` 实际包含 catalog.json、mock-prices.csv、mock-prices-metadata.json；运行时无需宿主机 data 挂载 |
| 发布 Compose | 分别解析基础与合并配置，替换镜像前缀/标签 | 基础恰好 5 个 image 服务且无 build；叠加文件为 4 应用补 build/platform；前缀和标签实际替换正确 |
| 网络/凭据 | 检查解析配置、公开入口与服务名 | HTTP 走 identity/trade/ai 服务名；Key 仅归 ai，模板模式通过进程空格覆盖防止回退读取 `.env`；trade/identity 各使用本服务 JDBC 账号；Nginx 不开放 `/internal/` |
| 就绪 | `up db` → `init.sh` → `up --no-build --wait` | 四份迁移（V001–V004）全部 SKIP 校验通过（`migrations=4, catalog_versions=2, skus=68, fields=31, options=153`），五容器 healthy；db 健康检查实际执行 `SELECT 1`；identity/trade 就绪接口也查询 JDBC `SELECT 1` |
| 断开 ai 的启动依赖 | web 仅依赖 identity/trade；Nginx 动态解析 Docker DNS | ai 停止时 web 仍 healthy，手动交易与 `/api/trade/drafts/{template,audit}`、`/api/trade/quotes` 可用；`/api/ai/advisor` 返回 503 `AI_UNAVAILABLE`；容器恢复后自动重连 |
| 全新项目卷 | 随机项目名（本轮 `idle-market-verify-e55bf220`）与 18080/25432，先启动 db 并查业务 schema，再初始化和启动五服务 | 初始业务 schema 数为 0；四迁移（V001–V004）全部 APPLIED；17 项结构/初始化/清理检查与 **84 项**公开入口检查通过（2026-12-09 16:31 +08:00）；随后只清理该复验项目及卷 |

基础 Compose 的卷声明没有 external/name，也没有 container_name。Compose 根据 `-p` 生成实际卷名；并非依赖预先建立的外置卷。本轮全新项目使用镜像启动应用，没有应用源码、构建目录或宿主机 data 挂载。

## 五场景与三大 AI Agent 端到端实测

最终主项目五场景回归为 **2026-12-09 16:30:49–16:31:07 +08:00**，**166 项**检查全部通过；新增三大 AI Agent 端到端及停服隔离复测（`scripts/smoke-agents.ps1`）为 **2026-12-09 16:31:56–16:32:10 +08:00**，**53 项**检查全部通过。每项证据包含 requestId、预期、实际和通过标志；HTTP 还记录状态码与耗时。指标为本机少量测试的观测值，不推断生产容量或 SLA。

| 场景 | 起始状态与操作 | 指标与预期 | 最终实测 | 结论 |
| --- | --- | --- | --- | --- |
| 1 三品类正常交易 | 新卖家/A/B；手机选 iPhone 17 (8 GB/256 GB) 维修未知+边框磕碰+数据线，笔记本选 MacBook Air 13 (M5, 16 GB/512 GB) 键盘未知，平板选 iPad Pro 11 (M5, 12 GB/256 GB Wi-Fi) 维修未知+手写笔；生成草稿、定价、发布并切买家确认 | 事实完整；标注模拟样本；各匹配 5 条；整数分数值准确；三笔订单 COMPLETED、商品 SOLD | 手机（STRUCTURAL）420000 分（Q25/Q75 410000/430000）；笔记本 700000 分（680000/720000）；平板 640000 分（630000/650000）；三笔订单完成；模板来源和 MODEL_NOT_CONFIGURED 正确 | 自动模板模式通过；本轮真实 AI/AI_TOOL 待本人补验 |
| 2 输入与权限 | 跨品类 SKU/字段、不兼容内存组合；无 JWT 下单；A 建立新订单，B 尝试确认 | 字段错误和可选值；401；403 且状态/锁不变 | 非法校验及发布 422；包含 skuId/laptop.ram 字段错误；未登录 401（携带同 `X-Request-Id`）；B 确认 403；A 订单仍 PENDING，商品仍 LOCKED | 通过 |
| 3 并发与重试 | 三轮；每轮全新竞争商品，另备冲突商品；A/B 的 HTTP 异步任务全部发出后再等待结果 | 每轮状态 201+409；有效订单数 1；赢家同键重放 200 原单；同键另一商品 409 | 三轮均只有 1 笔 PENDING/COMPLETED 订单；重放同单号；异载荷 IDEMPOTENCY_CONFLICT；另一商品仍 ON_SALE；赢家均可确认 | 通过，未发现超卖或残留锁 |
| 4 AI 故障隔离 | `stop ai` 后请求 AI、改走模板/统计，手工售价发布、下单并成交；`start ai` 后复查；另跑超时注入 | AI 错误清晰，手动完整交易成功；恢复有响应；超时有原因码和关联日志 | 停服 AI 返回 503/AI_UNAVAILABLE，包含手动填写提示；423800 分手动交易完成；ai 恢复 **4096 ms**；模型替身延迟 1800 ms、截止 700 ms，API **906 ms**（5 跳关联请求）返回 MODEL_TIMEOUT/STATISTICS，仍为 420000 分 | 停服隔离与模板恢复通过；真实模型恢复调用待本人补验 |
| 5 数据与恢复 | 同一打包 CSV 连续 reload 两次，重复 init，重启 db/trade；重新查询订单、字典、样本和报价 | 无样本增长/重复，业务状态持久，报价固定，记录恢复耗时 | 3594→3594→3594→重启后3594；字典仍 `2026.12.08-v2`；本轮 8 笔订单 ID、商品 ID、金额与状态全部一致；固定手机价仍 420000/410000/430000；恢复及数据复查通过 | 通过 |
| A1 卖家多风格草稿与合规自检 | 对同一手机配置依次请求 `objective` / `sincere` / `concise` 三风格草稿；再调用 `/api/ai/drafts/audit` 分别测正常文案与矛盾/异常偏离价文案 | 三风格文案互异且保留全部瑕疵/未知/配件事实；正常文案 PASS（0 WARN）；矛盾文案（无维修/完美无瑕/送充电头 + 9000 元）WARN 且命中对应字段 | 三风格产出 3 份不同标题与详情，均含 `auditHints`（5 条）；正常文案 `passed=true`（`RULES`，trace 含 `get_facts`/`get_mock_quote`）；矛盾文案 `passed=false`，命中 7 项 WARN（覆盖 `title`/`defects`/`unknown`/`accessories`/`price`） | 自动离线规则模式通过；真实 AI 风格改写/点评待本人补验 |
| A2 卖家多工具定价分析 | 先发布 1 台 3880 元同款手机在售竞品，调用 `/api/ai/quotes` 获取多工具行情诊断 | 返回 `strategy` 三档价、`factors` 成色/瑕疵折价阶梯、`marketComp` 在售竞品统计与非空 3 步 `trace` | `medianFen=420000`，`strategy` 为 410000/420000/430000 分；`factors` 近新无瑕基准 460000 分（成色 3 档 / 瑕疵 4 档）；`marketComp` 命中在售 1 件最低 388000 分；`trace` 含 `get_mock_quote`/`get_price_factors`/`get_active_market_comp` | 自动统计模式通过；真实 `AI_TOOL` 解释待本人补验 |
| A3 买家 AI 选机与验机顾问 | 发布手机（3880 元含边框磕碰+维修未知）、笔记本（7000 元）、平板（5900 元含屏幕亮点+手写笔）三台在售商品；买家调用 `/api/ai/advisor` 进行手机检索与多轮平板追问，并核验容器日志 | 返回真实在售 `listingId` 推荐卡、精确行情对比 `valueVerdict`、针对瑕疵/未知项的 `inspectionChecklist` 与 `trace`，且 `X-Request-Id` 与容器日志关联 | 手机查询命中 388000 分在售商品（中位价 420000 分、`valueVerdict="超值捡漏"`、`valueBadge="低于行情 ¥320 · 超值捡漏"`、2 条风险提示、6 条定向验机清单、4 步 `trace`）；多轮平板追问命中 590000 分在售平板（`valueVerdict="略高于行情"`、6 条清单）；`requestId=97cc1272-80ff-4de1-89e1-8cbbb507148b` 在 `ai`/`trade` 日志中关联 5 行（含 `event=ai_result operation=advisor`） | 自动规则导购通过；真实 `AI_AGENT` 联调待本人补验 |
| A4 新 Agent 停服隔离复测 | `docker compose stop ai` 后调用 `/api/ai/advisor`、`/api/trade/drafts/audit`、`/api/trade/quotes` 与逛逛/详情/下单/成交；随后 `docker compose start ai` 恢复 | 顾问返回清晰 `503 AI_UNAVAILABLE`；`trade` 确定性自检/定价与传统交易链路零受影响；恢复后容器 `healthy` 且顾问可用 | `/api/ai/advisor` 返回 `503 AI_UNAVAILABLE`；`/api/trade/drafts/audit`（PASS+WARN）与 `/api/trade/quotes`（含三档策略/折价/竞品）均 200 正常；388000 分手机逛逛/详情/下单/成交全部成功；`ai` 启动恢复 `healthy`（总恢复耗时 **7140 ms**），顾问复测正常返回推荐卡 | 通过 |

补充浏览器与 HTTP 验证：
- `node scripts/browser-stage12.mjs`：**12/12 通过**（Nginx 加载构建产物、三品类字典校验与互斥组、跨品类清理、RAM/品牌级联、390px 移动端三按钮切换零溢出、无 JS 报错）。
- `node scripts/browser-stage3.mjs`：**17/17 通过**（注册登录、手机/笔记本/平板发布、平板品类筛选、搜索/下单/取消/重购/成交、会话隔离、移动端适配、无 JS 报错）。
- `node scripts/browser-stage45.mjs`：**10/10 通过**（缺项先校验、未知/瑕疵/配件保留、三品类模拟价格标识、笔记本与平板 2 条低样本空报价、迟到响应不能覆盖改动、移动端 AI 失败降级、买家选机顾问抽屉 503 优雅降级与 390px 零溢出、顾问推荐卡/验机清单/trace 渲染及一键跳转商品详情抽屉、无 JS 报错）。

以上 **39 项** DOM 回归、**166 项**主项目五场景、**84 项**空卷公开入口检查与 **53 项**新 Agent 端到端验收验证了三大 AI Agent 场景与三品类字典 v2 完整落地且零退化，但仍不替代本轮真实 DeepSeek Online 联网与人工网页截图证据。

场景 4 的超时注入在 Spring API 集成测试中使用固定模型 HTTP 服务和 trade HTTP 替身；检查请求头/正文 requestId 一致，5 跳上游 HTTP 请求均携带同编号，日志包含 facts_resolved、model_request、quote_result、ai_result。本轮最终编号为 `4439e158-4919-4434-8efa-9a7d45fd8db9`（耗时 `904 ms`）。另一个传输测试验证响应头到达后正文停滞仍会在 200 ms 截止；没有开放生产模型 endpoint 或故障注入后门。

样本恢复的持久源为镜像内只读打包的 `mock-prices.csv`，reload 只重新读取这一固定 classpath 资源，按 `(sample_version,sample_id)` 幂等合并至独立只读内存存储；它不会向真实交易表插入模拟成交。说明：`V001__service_tables.sql` 中的 `trade.mock_samples` 为预留表，保留其定义以保障历史迁移校验和一致，不承载运行时模拟定价读写。3594 为源样本总数（718 × 5 + 2 × 2），覆盖全部 3 品类 60 SKU × 3 成色 × 4 瑕疵组共 720 组：其中 718 组各含 5 条对称成交样本（原样保留手机 NONE/STRUCTURAL、笔记本 NONE、平板 NONE 4 组回归基线），另仅保留笔记本 `laptop.air_m5.24.1024`（近新/无瑕疵）与平板 `pad.ipad_pro_11_m5.16.1024.cellular`（近新/无瑕疵）2 组各 2 条低样本边界场景（报价留空，而这两个 SKU 其余 11 个成色/瑕疵组合仍各生成 5 条）。维护接口仅 `/internal/samples` 与 `/internal/samples/reload`，需内部令牌，Nginx 隐藏且 trade 无宿主端口；shell 从容器环境读取令牌，不把值带到宿主命令参数或输出。

## 本地事务如何防止超卖

下单先按 `(buyer_id,idempotency_key)` 查询已有单，再检查商品状态，因此商品已完成时重放仍能返回原单。新订单在 trade 自己的 READ_COMMITTED 本地事务内，执行带条件的 `UPDATE trade.listings ... WHERE status='ON_SALE' AND locked_order_id IS NULL`，然后插入订单。条件更新获得行锁，竞争请求等待并重新检查条件；只有一个请求能更新 1 行。商品锁定和订单写入同时提交，插入或约束检查失败会连同商品锁回滚。

数据库的 `(buyer_id,idempotency_key)` 唯一约束和“同商品仅有一笔 PENDING/COMPLETED 单”的部分唯一索引提供补充保护。同键异商品返回 409；捕获唯一冲突后，先退出并回滚原事务再读取赢家，避免半提交或孤立商品锁。确认/取消还会锁定状态转换、核对操作者和商品当前锁定单号。买家 B 越权在事务内拒绝，原待确认单与商品锁均不变。

这些写入全部由 trade 的 JDBC 账号完成，不需要跨服务分布式事务；identity 的用户存在性通过 HTTP 核验，服务不会跨 schema 查表。金额始终为整数分，页面展示才换算元。

## 三大 AI Agent 编排边界、故障隔离与共享数据库实例影响

```mermaid
flowchart LR
    Browser["浏览器 127.0.0.1:8080"] --> Web["web (Nginx / Vue 3)"]
    Web -->|"/api/auth/*"| Identity["identity (18081)"]
    Web -->|"/api/trade/* 写操作 + 降级直连"| Trade["trade (18082)"]
    Web -->|"/api/ai/* 只读 Agent 入口"| AI["ai (18083)"]

    subgraph Agents["ai 服务只读 Agent 编排（严禁写库/下单/改价）"]
        DraftAgent["多风格草稿 & 发布前合规自检 (/api/ai/drafts, /api/ai/drafts/audit)"]
        QuoteAgent["多工具行情诊断 & 三档定价策略 (/api/ai/quotes)"]
        AdvisorAgent["买家 AI 选机 & 验机比价顾问 (/api/ai/advisor)"]
    end

    AI --> DraftAgent
    AI --> QuoteAgent
    AI --> AdvisorAgent

    DraftAgent -->|"只读 HTTP: /internal/facts, /internal/quotes"| Trade
    QuoteAgent -->|"只读 HTTP: /internal/facts, /internal/quotes, /internal/quotes/factors, /internal/market/comp"| Trade
    AdvisorAgent -->|"只读 HTTP: /internal/catalog/summary, /internal/market/search, /internal/quotes, /internal/quotes/factors"| Trade
    AI -->|"身份核验 HTTP"| Identity
    Trade -->|"身份核验 HTTP"| Identity
    AI -.->|"可选 HTTPS (默认离线置空)"| DeepSeek["DeepSeek"]

    subgraph DB["同一 openGauss 实例 / 命名卷"]
        IdentitySchema["identity schema"]
        TradeSchema["trade schema"]
    end
    Identity -->|"identity_app"| IdentitySchema
    Trade -->|"trade_app"| TradeSchema
```

架构边界约束：
1. **写操作不经过 Agent**：商品发布、锁单下单、确认成交与取消均直接通过 `/api/trade/*` 在 `trade` 本地事务完成，由卖家/买家显式确认；`ai` 服务不连接数据库，且其 4 个买家/卖家工具（`/internal/catalog/summary`、`/internal/market/search`、`/internal/quotes/factors`、`/internal/market/comp` 以及原有的 `/internal/facts`、`/internal/quotes`）全为只读内部接口，经 `INTERNAL_API_TOKEN` 鉴权并由 Nginx 在公网入口一律返回 `404`。
2. **停服可降级**：当 `ai` 容器停服或外部模型超时/异常时，Nginx 对 `/api/ai/*` 返回 `503 AI_UNAVAILABLE`；卖家草稿/合规自检/多工具定价自动降级至 `trade` 确定性端点（`/api/trade/drafts/template`、`/api/trade/drafts/audit`、`/api/trade/quotes`），买家顾问抽屉展示清晰离线提示而不阻塞传统浏览、详情、下单与成交。
3. **防幻觉与数值权威回填**：价格分位数、三档策略价、折价阶梯、在售竞品与买家推荐卡的 `listingId`/`priceFen`/`medianFen` 一律由后端按 `trade` 工具实测结果强校验与权威回填，拒绝编造不存在的在售商品 ID 或承诺词。

| 故障位置 | 可以继续的能力 | 受影响能力及机制 |
| --- | --- | --- |
| ai 容器或外部模型 | 静态页面、账号、手动发布/下单/确认、trade 多风格模板/规则合规自检/多工具统计定价 | `/api/ai/*`（含 `/api/ai/advisor`）由 Nginx 返回明确 503 `AI_UNAVAILABLE`，页面卖家侧改走 `trade` 确定性接口、买家侧提示离线并可继续逛逛下单；模型超时由 ai 返回有原因码的模板/规则/统计结果，不覆盖数值或阻塞手动交易 |
| identity | 静态页面、公开字典；数据库可用时公开商品查询 | 登录/账号接口失效；trade/ai 每次受保护请求都经 HTTP 核验身份，故手动交易也受身份依赖影响，不能把 ai 隔离结论推广到 identity |
| 共享 openGauss 实例/卷 | Nginx 静态页面、trade 的 classpath 字典；已加载的 CSV 本身仍在内存 | identity 用户读写和 trade 商品/订单读写同时受影响；identity/trade 就绪 SQL 失败返回 503/DOWN；受保护的 trade/ai 还会因 identity 核验失败返回 503；公开商品查询可能返回数据库相关 5xx |

schema 和账号隔离约束数据访问，不隔离同一实例的停机、磁盘、CPU/内存资源竞争。ai 自身健康接口仍是进程健康，不能据它判断交易依赖全部可用。恢复指标以经公开入口完成数据查询/报价复查为准，且不代表备份恢复或单实例高可用。本轮没有断开宿主机网络，也未进行丢卷、数据损坏或备份恢复实验。

默认模型单次 8 秒、最多两次请求且无自动重试；trade 内部 HTTP 单次 3 秒；Nginx/页面 AI 等待上限 25 秒。提高模型超时需同步核对总预算。本轮使用固定超时注入验证传输截止、回退与关联日志，不将其当成真实供应商性能数据。

## 问题、修复和复验

| 首次现象 | 处理 | 复验材料 |
| --- | --- | --- |
| 沙箱不能访问 Docker Desktop named pipe | 使用已授权的本机执行环境访问该项目 Docker 引擎 | 后续实际镜像构建、五容器与两个项目入口检查通过 |
| 宿主 Vite `EPERM realpath ... web/src/main.js` | 在授权环境中重新执行 ci/test/build，保留原失败日志 | `stage6-web-build.log` 失败；`stage6-web-build-recheck.log` 成功 |
| 沙箱 Maven 停滞于 Mockito 动态附加 | 停止并核对本项目构建/测试进程，在授权环境重跑 clean verify | `stage6-maven-verify-initial.log` 保留停滞；`stage6-maven-verify.log` 79 项通过 |
| 首轮 web Docker 构建找不到测试所需 catalog.json | builder 加入同一字典资源，运行时仍只复制静态产物 | `stage6-compose-build.log` 失败；recheck/final 日志成功 |
| Nginx map 报 `unexpected "{" in default.conf:2` | 给正则加引号，独立 nginx -t 后重建 | 已运行的 web 也通过 nginx -t |
| trade 降级正文 requestId 原先另生随机值 | 改用 RequestTraceFilter 当前编号；Nginx 统一生成/传递编号，故障响应也保留 | 两条 trade 降级接口与全部公开 HTTP 步骤验证响应头/正文编号匹配 |
| 冒烟脚本误用 laptop.memory | 按现有字典改为 laptop.ram，不改变字典或迁移 | `stage7-smoke-initial.*` 留存失败；最终 148 项通过 |
| 模板模式可能碰到已配置真实模型的服务 | 有 Compose 控制时先应用空密钥配置；仅公开接口模式直接访问 trade 模板/统计 | 最终整套脚本与空卷复验通过，无真实模型调用 |
| 后端链路追踪、异常处理、检索与 AI 校验加固 | `RequestTraceFilter` 提前至安全拦截之前确保 401/503 带同 `X-Request-Id` 并透传至 `identity`；统一异常区分 `DB_UNAVAILABLE`（503）与 `INVALID_REQUEST`/405 并隔离字典错误格式；订单视图隐藏 `idempotencyKey` 并输出 UTC ISO-8601（`Z`）；空关键词检索省略 `LIKE` 并转义通配符；`FactsService` 启动期 fail-fast；`DraftValidator`/`DeepSeekClient`/`TradeClient` 强化防绕过与脱敏 | `mvnw clean verify` 扩至 91 项全通；401 网关抽检与 148 项容器回归通过 |
| Nginx 网关加固与前端方向 A 视觉重构 | Nginx 启用 `gzip`（含 `Vary: Accept-Encoding`）、静态资源缓存分层及安全响应头（`X-Content-Type-Options`、`X-Frame-Options`、`Referrer-Policy`）；前端修复超时/网络异常提示、重构页面视觉并补充展示工具函数与单测 | 网关响应头抽检通过；Vue 单测扩至 21 项全通；三套原样浏览器回归 33 项全通 |
| 新增平板品类与三品类近 1 年主力机型字典 v2 升级及全 60 SKU 模拟行情扩充 | `catalog.json` 升至 `2026.12.08-v2`（3 品类 / 60 SKU / 31 字段 / 143 选项），新增 openGauss 幂等增量迁移 `V004__catalog_v2.sql`（保留 V001–V003 校验和与外键），通过 `scripts/generate-mock-prices.mjs` 将 `mock-prices.csv` 扩充至 **3594 条**（覆盖全 720 组：718 组各 5 条 + 2 组低样本边界），适配 `trade`/`ai` 与方向 A 前端（含平板双线稿 SVG 与移动端 3 列品类切换） | `check-source`（含 `generate-mock-prices --check`）、Maven 149 项（含全 720 组覆盖与单调性测试）、JDBC 20 项、Vue 25 项、浏览器 37 项、主项目五场景 166 项与独立空卷 4 迁移 84 项全通 |
| Windows 模板模式 `DEEPSEEK_API_KEY=''` 删除环境变量导致 Compose 回退读 `.env`，以及 PS 5.1 回归脚本兼容 | 在 `scripts/runtime-env.ps1` 离线/模板模式改以单空格 `' '` 占位覆盖进程变量（防止 `docker compose` 读取 `.env` 密钥，同时满足 `DeepSeekClient` `key.isBlank()` 判空）；在 `smoke.ps1`、`verify-compose.ps1`、`check-source.ps1`、`test-stage67.ps1` 中补齐 PowerShell 5.1/7 双兼容处理；新增 `scripts/smoke-agents.ps1` | 四镜像重建后全套零退化复验通过（Maven 172 项、Vue 28 项、浏览器 39 项、`test-stage67.ps1 -FreshProject` 166+17+84 项、`smoke-agents.ps1` 53 项全通） |
| 首页残留测试脏商品、分页件数显示歧义及买家顾问配件偏好排序 | 新增 `scripts/seed-market.ps1`（`-CleanTestData` 精准清理自动化测试前缀与脏标题且严格保留 `stage2-jdbc-*` 探针，`-SeedListings` 幂等上架 42 件覆盖 3 品类 14 厂商的真实在售数码并支持 `-VerifyAudit`）；`GET /api/trade/listings` 增量返回 `total` 且前端改为 `共 {{ total }} 件` 与总页数展示；`AdvisorService` 补充手写笔/键盘配件偏好加权并稳固 `smoke-agents.ps1` 平板追问语境 | Maven 174 项、Vue 28 项、四镜像重建、浏览器 39 项、`test-stage67.ps1 -FreshProject`（166+17+84）与 `smoke-agents.ps1`（53）全通；执行 `seed-market.ps1 -CleanTestData -SeedListings -VerifyAudit` 清理 111 笔测试订单 / 145 件测试商品 / 87 个测试账号并幂等上架 42 件真实在售数码（42/42 合规自检 PASS，二次执行 0 新增 / 42 跳过） |

## 脱敏证据与待补项

证据均在被忽略的 `docs/evidence/local/`，未加入 Git 或 Docker 上下文。

| 文件 | 内容 |
| --- | --- |
| [stage67-environment.json](evidence/local/stage67-environment.json) | 运行环境、实际 SQL 版本、四镜像 ID/平台和五服务健康状态 |
| [stage6-maven-verify.log](evidence/local/stage6-maven-verify.log) | 历史 stage 6 clean verify 日志；本轮已扩至 **174 项**单测全部通过（common 5 / identity 4 / trade 93 / ai 72） |
| [stage6-web-build-recheck.log](evidence/local/stage6-web-build-recheck.log) | 历史 stage 6 前端构建日志；本轮已扩至 **28 项** Vue 单测与生产构建（CSS 53.12 kB / JS 148.00 kB）通过 |
| [stage6-compose-build-final.log](evidence/local/stage6-compose-build-final.log) / [stage6-startup.log](evidence/local/stage6-startup.log) | 四镜像构建、数据库 init 与五容器就绪 |
| [stage6-trade-packaged-resources.log](evidence/local/stage6-trade-packaged-resources.log) | 运行容器 JAR 内三个实际资源路径 |
| [stage7-smoke.json](evidence/local/stage7-smoke.json) / [stage7-smoke-request-trace.log](evidence/local/stage7-smoke-request-trace.log) | 最终主项目五场景 **166 项**（2026-12-09 16:30）及真实 ai/trade 容器关联日志 |
| [stage7-agents.json](evidence/local/stage7-agents.json) / [stage7-agents-request-trace.log](evidence/local/stage7-agents-request-trace.log) | 新增三大 AI Agent（多风格草稿与合规自检、多工具定价诊断、买家 AI 选机与验机顾问）及 `ai` 停服隔离 **53 项**实测（2026-12-09 16:31）与跨容器关联日志 |
| [stage7-model-timeout.json](evidence/local/stage7-model-timeout.json) / [stage7-timeout-request-trace.log](evidence/local/stage7-timeout-request-trace.log) | 最终 **904 ms** 超时回退、同一 requestId（`4439e158-4919-4434-8efa-9a7d45fd8db9`）的 5 跳关联事件；详细执行见 stage7-timeout-recheck.log |
| [stage7-compose-verification.json](evidence/local/stage7-compose-verification.json) / [stage7-fresh-smoke.json](evidence/local/stage7-fresh-smoke.json) | 17 项结构/空卷 4 迁移/清理检查（`idle-market-verify-e55bf220`），以及镜像部署后的 **84 项**公开入口回归 |
| browser-stage12.json / browser-stage3.json / browser-stage45.json | 最终三套 Playwright 浏览器回归共 **39 项**（12+17+10，含买家顾问抽屉降级与推荐跳转）全部通过，均不含截图 |

尚需本人在阶段 8 冻结版本前按 [手册取证清单](manual-stage67.md#人工截图和录像) 人工补录：
1. **真实 DeepSeek Online 模式联调（三大 AI Agent 联网实测）**：由本人按手册在 `.env` 配置本机 `DEEPSEEK_API_KEY`，执行 `. ./scripts/compose-env.ps1 -Online` 并重建 `ai` 容器后，实测以下三项联网场景并留存脱敏证据（严禁暴露真实 Key 或 Authorization 请求头）：
   - 运行 `./scripts/smoke.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Online -ConcurrencyRounds 1 -EvidenceName stage7-online`（验证三品类 `AI` 草稿与 `AI_TOOL` 多工具定价分析）；
   - 运行 `./scripts/smoke-agents.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Online -WithCompose -EvidenceName stage7-agents-online`（验证三风格 `AI` 文案、`AI_AUDIT` 合规自检点评、`AI_TOOL` 多工具定价诊断、买家 `AI_AGENT` 选机与验机比价顾问以及 `X-Request-Id` 跨容器日志关联）；
   - 完成后执行 `. ./scripts/compose-env.ps1; docker compose up -d --no-build --force-recreate --wait ai` 恢复默认离线模板模式。
2. **新版 UI 截图与录屏清单（覆盖方向 A 三品类 + 三大 Agent 场景）**：
   - `stage6-build-images-health.png`：四镜像 `linux/amd64` 信息与 `docker compose ps` 五容器 `healthy`；
   - `stage7-seller-multistyle-audit.png`：卖家发布页三风格草稿切换（`客观参数` / `自用真诚` / `极简速出`）与发布前合规自检（PASS 绿标与矛盾/异常价 WARN 清单）；
   - `stage7-seller-multitool-quote.png`：三品类（手机/笔记本/平板）多工具定价诊断卡（模拟中位价/四分位、三档策略价胶囊、成色/瑕疵折价阶梯、同款在售竞品与可展开 Tool Trace）；
   - `stage7-buyer-advisor-drawer.png`：买家侧「AI 选机与验机比价顾问」抽屉（含真实在售推荐卡、`超值捡漏`/行情对比徽章、定向线下验机清单、Tool Trace 及点击跳转详情抽屉）；
   - `stage7-completed-orders.png`、`stage7-input-permission.png`、`stage7-concurrency.png`、`stage7-restart-persistence.png`、`stage7-timeout-trace.png`：三品类成交终态、输入/权限校验、并发幂等、重启持久性与超时关联日志；
   - `stage7-ai-down-manual.png`：`docker compose stop ai` 后顾问抽屉显示 503 优雅离线提示、卖家侧无缝降级至 `trade` 模板/规则自检/直接统计且手动发布下单成交，随后 `docker compose start ai` 恢复；
   - `stage7-online-ai.png`：真实 DeepSeek Online 模式下 `AI` / `AI_AUDIT` / `AI_TOOL` / `AI_AGENT` 来源标识与脱敏日志；
   - `stage6-build-and-stage7-trades.mp4` 与 `stage7-failure-and-recovery.mp4`：全流程构建/三品类交易/三大 Agent 演示及 `ai` 停服降级恢复录像。
3. **干净的 Git 基线与版本标签**：当前仓库 `master` 尚无提交、源码均处于未跟踪状态；需在补齐上述人工取证并核对 `.gitignore` / `.dockerignore` 后，由人工建立干净的 Git 首次提交与发布标签，再将本草稿待补结论更新为实测并封入阶段 8 交付包。
