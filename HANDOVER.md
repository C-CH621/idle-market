# 二手闲置交易平台（拾闲）· 组内二次开发交接说明书

本项目可从 Git 仓库克隆，或从源码压缩包解压。首次启动需构建应用镜像。所有脚本均通过 `$PSScriptRoot` 自动定位项目根目录，无需固定到特定盘符或桌面路径；临时文件、Maven 与 npm 缓存均自动收敛在项目 `.local/` 目录下。

---

## 1. 环境要求（硬性版本门槛）

| 组件 | 最低/指定要求 | 说明与注意事项 |
| --- | --- | --- |
| 操作系统与终端 | Windows 11 + PowerShell（5.1 或 7+） | 推荐默认环境；核心构建与 Compose 命令亦兼容 macOS / Linux |
| 容器引擎 | Docker Desktop（**Linux 容器模式**，`linux/amd64`） | 本源码包**不含离线镜像**，首次构建需拉取 openGauss、Maven/Temurin、Node、Nginx 基础镜像；国内网络若拉取 Docker Hub 较慢，请自行配置镜像源或代理。**Apple Silicon (M 系列) Mac** 需在 Docker Desktop 中确认开启 `amd64` / Rosetta 兼容 |
| JDK | **JDK 21**（对应根 `pom.xml`） | 仅宿主机编译/IDE 调试需要；如使用容器构建可暂不依赖宿主机 JDK。Maven 使用自带 `./mvnw` / `.\mvnw.cmd`，无需单独安装全局 Maven |
| Node.js | **`>= 22.12.0`**（对应 `web/package.json`） | 前端使用 Vite 7，**Node 18 / 20 会直接报错**，请务必升级至 22.12.0 及以上 |
| Git | **非强制** | 下载源码压缩包可直接开发。若未安装 Git，执行 `.\scripts\toolchain.ps1` 时可跳过其中的 `git --version`，或改为逐项检查：`docker version`、`docker compose version`、`java -version`、`node --version` |

> 若 Windows PowerShell 提示“禁止运行脚本”，可在当前窗口先执行一次会话级放行：
> ```powershell
> Set-ExecutionPolicy -Scope Process -ExecutionPolicy Bypass
> ```

---

## 2. 首次配置 `.env`（唯一必改配置）

1. 在项目根目录将样例配置复制为本机 `.env`：

```powershell
Copy-Item .env.example .env
```

2. 打开 `.env`，将以下 **4 个占位项**替换为本机专用凭据：

| 变量名 | 替换要求 |
| --- | --- |
| `GS_PASSWORD` | openGauss 管理员密码，**16–32 位**，须同时包含大写字母、小写字母、数字和特殊字符（`@#%_*?!+-.`） |
| `IDENTITY_DB_PASSWORD` | `identity_app` 数据库账号密码，规则同上（建议与另外两个密码不同） |
| `TRADE_DB_PASSWORD` | `trade_app` 数据库账号密码，规则同上（建议与另外两个密码不同） |
| `JWT_SECRET` | JWT 签名密钥，**至少 32 字节**随机字符串 |

3. 其他可选配置说明：
   - **`DEEPSEEK_API_KEY`**：留空时仍可浏览、发布、下单、约面交和确认成交，草稿及基础估价使用模板或模拟统计。私信文字和图片需要审核通过才能发送。体验完整私信功能时，填入自己的 API Key，并在加载环境时显式加 `-Online`。
   - **`INTERNAL_API_TOKEN`**：在 Windows 下留空时，`.\scripts\compose-env.ps1` 会在 `.local/run/internal.secret` 自动生成并持久化 48 字节随机内部令牌；在 macOS/Linux 手动运行 `docker compose` 前，请直接在 `.env` 中填入不少于 32 字符的随机串。
   - **安全警告**：`.env` 已被 `.gitignore` 和 `.dockerignore` 忽略，**严禁提交到仓库、截图外传或随压缩包发给他人**。

---

## 3. 首次从零构建、启动与灌入演示数据

在项目根目录打开 PowerShell，按以下顺序逐条复制执行：

```powershell
# 1) 加载本机运行环境（默认离线禁用模型 Key；如需启用真实 DeepSeek 请改为：. .\scripts\compose-env.ps1 -Online）
. .\scripts\compose-env.ps1

# 2) 构建 4 个应用镜像（web / identity / trade / ai，均为 linux/amd64）
docker compose -f compose.yaml -f compose.build.yaml build

# 3) 先启动 openGauss 数据库并等待就绪
docker compose up -d db

# 4) 初始化 schema、独立数据库账号及 V001–V007 版本化迁移（幂等，可重复执行）
docker compose exec -T db bash /project-db/init.sh

# 5) 启动全部服务（不再重复构建）
docker compose up -d --no-build

# 6) 检查 5 个容器是否全部为 Up (healthy)
docker compose ps

# 7) 可选：幂等灌入 42 件演示在售数码商品
.\scripts\seed-market.ps1 -SeedListings
```

启动完成后，在浏览器打开 **`http://127.0.0.1:8080`** 即可查看完整在售商品页并进行注册、发布、下单及 AI 辅助功能体验。

> **macOS / Linux 提示**：核心 `compose.yaml`、`compose.build.yaml`、4 个 `Dockerfile`、`db/init.sh`、`./mvnw` 与 `npm` 均为跨平台实现。请先在 `.env` 中一并填好 `INTERNAL_API_TOKEN`（至少 32 字符），随后可直接执行等价命令：
> ```bash
> docker compose -f compose.yaml -f compose.build.yaml build
> docker compose up -d db
> docker compose exec -T db bash /project-db/init.sh
> docker compose up -d --no-build
> docker compose ps
> ```

---

## 当前功能验收

| 场景 | 验收要点 |
| --- | --- |
| 我的闲置 | 用两个账号分别发布商品，确认各自只能在「我的闲置」里看到自己的商品。公共列表只在本人的商品上显示「我发布的」。 |
| 心愿清单 | 从列表或详情保存另一账号的在售商品，刷新后仍能看到。商品下架后清单显示「已下架」，仍可移除。 |
| 私信与未读 | 用一个账号在商品详情发起私信，另一个账号在右上角「消息」看到红点，打开会话后消失。无关账号无法读取私信和图片。 |
| AI 审核 | 使用虚构测试账号发送正常文字及验机图。带有虚构微信号的文字或截图、二维码和站外结账引导应被拦截。审核服务故障时保留草稿。 |
| 面交交付 | 买家下单后双方提出或确认时间、地点和备注。模拟未确认订单到期后检查商品恢复在售。 |

已有环境升级时，保留数据库卷与 `.env`，重新构建新版服务镜像，运行 `db/init.sh` 应用新迁移，然后重启服务。V005 引入实拍图、订单过期和面交安排，V006 引入私信，V007 引入心愿清单。

## 4. 日常二次开发与验证工作流

### 4.1 容器局部重编（推荐）

只修改单个服务代码时，无需全量重建 4 个镜像，只需重建并重启对应服务（每次新开 PowerShell 需先执行 `. .\scripts\compose-env.ps1`）：

```powershell
# 示例：只改了前端 web/
docker compose -f compose.yaml -f compose.build.yaml build web
docker compose up -d web

# 只改了某个 Java 微服务（按需替换为 identity / trade / ai）
docker compose -f compose.yaml -f compose.build.yaml build trade
docker compose up -d trade
```

### 4.2 宿主机快调（IDE / Vite 热更新）

适合频繁修改代码、需要断点调试或前端热更新的场景：

1. 保持数据库容器运行，若已启动 Compose 应用容器，先释放 `8080` 端口（保留 `db` 与数据卷）：
   ```powershell
   docker compose stop web identity trade ai
   ```
2. **IDE 单独调试 Java 服务**：先在终端执行 `. .\scripts\runtime-env.ps1` 查看/注入所需环境变量（或将 `.env` 对应变量配置到 IDE Run Configuration），即可直接运行 `identity`（18081）、`trade`（18082）、`ai`（18083）。
3. **Vite 前端热更新调试**：
   ```powershell
   . .\scripts\env.ps1
   npm --prefix web ci
   npm --prefix web run dev
   ```
4. **一键本地打包并托管启停（宿主机 Java + 本地 Nginx 8080）**：
   ```powershell
   .\scripts\start-local.ps1 -Build   # 编译后端与前端，并在后台启动本地服务
   .\scripts\stop-local.ps1           # 停止本地 Java 进程与本地 Nginx（保留 db 容器）
   ```

### 4.3 常用自检与回归脚本

```powershell
# 1) 源码规范检查（忽略规则、.sh/mvnw 的 LF/BOM、字典 SQL 与模拟行情 CSV 一致性）
.\scripts\check-source.ps1

# 2) 后端 Maven 单元测试（依赖缓存收敛至 .local/m2）
.\mvnw.cmd -B -ntp "-Dmaven.repo.local=.local/m2" test

# 3) 前端单元测试
npm --prefix web test

# 4) 端到端主流程冒烟回归（需 5 个 Compose 容器均已 healthy）
.\scripts\smoke.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Template -WithCompose

# 5) 三大 AI Agent 与停服降级专项回归
.\scripts\smoke-agents.ps1 -BaseUrl http://127.0.0.1:8080 -Mode Template -WithCompose
```

> 跑完冒烟脚本后，如需恢复干净的演示商品页，重新执行 `.\scripts\seed-market.ps1 -CleanTestData -SeedListings` 即可。

---

## 5. 代码目录速览

| 目录 / 文件 | 职责说明 |
| --- | --- |
| `services/common/` | 跨服务普通共享库：JWT 签发/验签、HTTP 身份核验客户端、内部服务令牌、`X-Request-Id` 链路透传与通用 HTTP 契约 |
| `services/identity/` | 身份认证微服务（端口 `18081`）：用户注册、BCrypt 密码散列、登录签发 JWT、内部用户信息查询，独占 `identity` schema |
| `services/trade/` | 核心交易微服务（端口 `18082`）：三品类字典校验、商品发布/列表/详情/检索、事务锁单下单（含幂等）、成交/取消状态机、模拟行情统计与内部只读查询工具，独占 `trade` schema |
| `services/ai/` | AI 只读编排微服务（端口 `18083`）：三大只读 Agent（多风格草稿与合规自检、多工具行情诊断与三档定价、买家选机与验机顾问）、DeepSeek HTTPS 调用与离线模板兜底；**无数据库访问权限** |
| `web/` | Vue 3 + Vite 7 前端工程与 Nginx 入口配置（`Dockerfile`、`nginx.conf`、`nginx.local.conf`、单测及路由代理） |
| `db/` | openGauss 初始化脚本 `init.sh`、统计校验 SQL `counts.sql` 以及按序执行的版本化迁移 `db/migrations/V001–V007` |
| `data/` | 商品品类/SKU/字段/选项唯一规则源 `catalog.json`、模拟成交行情样本 `mock-prices.csv` 及快照元数据 |
| `scripts/` | 环境加载、源码卫生检查、字典/行情生成校验、本地启停、冒烟回归、演示数据灌入与源码封包脚本 |
| `docs/` | 分阶段验收记录、架构评估报告与人工操作手册（`docs/evidence/local/` 仅存本地原始证据，不入包） |

---

## 6. 二次开发不可破坏的 5 条红线

1. **数据库 Schema 严格隔离**：`identity` 服务仅使用 `identity_app` 访问 `identity` schema，`trade` 服务仅使用 `trade_app` 访问 `trade` schema，`ai` 服务不持有任何数据库账号。**严禁跨 schema 直连查表或建立跨 schema 外键**，所有跨服务数据交互一律走 HTTP 接口。
2. **金额统一使用人民币整数“分”**：后端接口、业务计算与数据库字段一律使用整数分（`*_fen`，`BIGINT` / `long`，禁止非正数与浮点计算），仅在前端展示层按需四舍五入为“元”。
3. **数据库迁移只增不改，且严禁使用 `ON CONFLICT`**：新增表结构或字典变更只能追加 `db/migrations/V008__*.sql` 及更高版本文件，**严禁修改已落库的 `V001`–`V007`**（`db/init.sh` 会校验已执行迁移的 SHA-256 checksum，改动将直接导致初始化失败）；同时 openGauss **不支持 PostgreSQL 的 `ON CONFLICT` 语法**，幂等写入请使用 `WHERE NOT EXISTS` 或兼容写法。
4. **字典与模拟行情同步生成并校验**：修改 `data/catalog.json` 或模拟行情生成脚本后，必须同步执行：
   ```powershell
   node scripts/generate-catalog-sql.mjs
   node scripts/generate-mock-prices.mjs
   .\scripts\check-source.ps1
   ```
   确保规则源、迁移 SQL 与 `data/mock-prices.csv` 保持完全一致。
5. **脚本换行与镜像平台约束**：所有 `*.sh` 脚本及根目录 `mvnw` 必须严格保持 **LF 换行且无 UTF-8 BOM**（防止 Linux 容器执行报 `\r` 错误）；所有容器与 `Dockerfile` 目标平台统一声明为 **`linux/amd64`**。
