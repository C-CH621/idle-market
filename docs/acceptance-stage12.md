# 阶段 1 / 2 本机实测验收

日期：2026-12-07（Asia/Shanghai）。根目录：`idle-market-dev/`。工作范围按本次请求为环境骨架与数据库/固定选项；参考实施方案第 2、3 页，没有执行其阶段 3–10 的交易、定价、AI、云部署或封包动作。

## 工具链检查

执行了 `docker version`、`docker compose version`、`docker info --format '{{.OSType}}'`、`git --version`、`java -version`、`node --version`，并补查 Maven、npm。逐项版本见根 README；完整当前输出在 `.local/tmp/toolchain.log`。

Docker Client/Server 均为 29.9.2，Docker Desktop 4.98.0，Compose v5.6.1，Linux/amd64 引擎；JDK 21.0.12、Node v24.22.3、Git 2.56.0.windows.4、Maven 3.9.11、npm 11.6.2、PowerShell 7.6.9。仅修改当前进程环境变量，未修改全局 PATH、Docker 设置或推送 Git。

## 后端构建与单测

根 POM 聚合 identity / trade / ai，各自可通过可执行 JAR 独立启动。三个健康接口实际经 Nginx 返回 `{"status":"UP"}`，不暴露数据库、环境变量或配置信息。

| 测试类 | 项数 | 失败 / 错误 / 跳过 |
| --- | ---: | --- |
| identity.HealthTest | 1 | 0 / 0 / 0 |
| trade.HealthTest | 1 | 0 / 0 / 0 |
| trade.CatalogApiTest | 18 | 0 / 0 / 0 |
| ai.HealthTest | 1 | 0 / 0 / 0 |
| 合计 | **21** | **0 / 0 / 0** |

CatalogApiTest 覆盖全部 8 个 SKU 的合法提交、2 个品类字典隔离、跨品类字段/选项/SKU、CPU/内存/硬盘非法组合、两个品类各自的 2 组互斥关系、9 个手机缺项提示、字典版本、单选多值与重复 ID、维修/键盘未知状态、缺失/未知品类、坏 JSON 与额外属性。

执行命令：`./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" clean verify`。最终日志 `.local/tmp/maven-final.log`；XML/TXT 报告在 `services/*/target/surefire-reports/`。trade JAR 内 `BOOT-INF/classes/catalog.json` 已与源 JSON 逐字节比较相等。启停脚本已实际验证“启动 → 停止三个监听端口 → 再启动 → 重复启动复用 Java”流程；`start-local.ps1 -Build` 会先停止本项目旧进程。

## 前端构建与页面验收

Vue 3.5.47 + Vite 7.3.8 的直接依赖锁定精确版本，锁文件已生成并通过 `npm ci` 实际重建。生产构建生成 `web/dist/index.html` 及 JS/CSS。Nginx 挂载构建结果，三个代理均保留原 `/api/...` 路径。初始依赖审计的 3 项高危告警已修复；同主版本升级后的 `npm audit --json` 结果为 0 项，且前端单测、构建、HTTP、浏览器检查均重新通过。原始与最终审计分别保存在 `.local/tmp/npm-audit-before.json`、`npm-audit-final.json`。

- 前端单测 **8 项通过**：每类全部 SKU、每类互斥选项、RAM 变更清理硬盘、品牌变更清理型号/CPU、Vue 响应式状态复制、跨品类值拒绝。
- Microsoft Edge 实际浏览器 **11 项 DOM 检查通过**：加载构建页、前端缺项、手机瑕疵/配件互斥、手机完整校验、品类切换全部清空、后端 422 和可补选值、内存切换清理硬盘且保留成色、笔记本未知键盘通过、品牌切换清理、390px 视口不溢出、无页面 JavaScript 异常。
- 浏览器测试没有截图、录屏或生成页面图像；人工取证另见清单。

日志：`.local/tmp/npm-ci.log`、`web-test.log`、`web-build.log`、`browser-stage12.log`；结构化浏览器证据：`docs/evidence/local/browser-stage12.json`。

## 数据库重复初始化检查

镜像为 `opengauss/opengauss-server:7.0.0-RC3.B025-amd64-openEuler22.03`，锁定摘要，实测数据库 build `01b7e318`。该版本是 RC，版本性质在 README 明示。数据库用 `idle-market_gauss-data` 命名卷；仓库 `db/` 只读挂载到 `/project-db`。端口仅映射宿主机 `127.0.0.1:15432`。

`init.sh` 以 LF / 无 BOM 保存，root 调用后切换为 omm。实际 gsql 就绪等待、初始化文件锁、事务迁移、校验和校验及版本登记已执行。成功应用 V001 / V002 后再次运行显示两项 SKIP。

| 对象 | 两次初始化 | 重启后 |
| --- | ---: | ---: |
| `project_meta.schema_migrations` | 2 → 2 | 2 |
| `trade.catalog_versions` | 1 → 1 | 1 |
| `trade.categories` | 2 → 2 | 2 |
| `trade.skus` | 8 → 8 | 8 |
| `trade.fields` | 18 → 18 | 18 |
| `trade.options` | 57 → 57 | 57 |
| `trade.field_skus` | 72 → 72 | 72 |
| `trade.option_skus` | 184 → 184 | 184 |
| `trade.option_exclusions` | 12 → 12 | 12 |

版本 `2026.12.07-v1`；JSON → V002 SQL 一致性检查通过。历史迁移校验和不匹配时脚本明确返回非零，不会悄悄改写字典。

## JDBC 账号与重启持久化检查

通过 `scripts/test-db.ps1` 从忽略的 `.env` 注入本地专用凭据，使用 openGauss `-og` 驱动直接进行真实 JDBC 连接。未用 omm 替代业务账号通过权限验收。

| 测试 | 实测结果 |
| --- | --- |
| identity_app 当前用户与 schema | `identity_app` / `identity` |
| identity.users INSERT / UPDATE / SELECT | 成功；固定探针用户保留 1 行，密码为 PBKDF2 散列 |
| trade_app 当前用户与 schema | `trade_app` / `trade` |
| trade.listings INSERT / UPDATE / SELECT | 成功；固定探针商品保留 1 行，金额 12345 分 |
| trade 字典中文 | `phone.repair.unknown` 查询为“未知”，编码正常 |
| identity_app 访问 trade | SELECT / INSERT / CREATE TABLE 均返回 42501 |
| trade_app 访问 identity | SELECT / INSERT / CREATE TABLE 均返回 42501 |
| 两账号访问 project_meta | 均返回 42501 |
| 非正金额更新 | 返回 CHECK 违反 23514，临时测试事务回滚 |
| identity DatabaseIT | 2 项，失败 0，错误 0，跳过 0 |
| trade DatabaseIT | 3 项，失败 0，错误 0，跳过 0 |

`verify-db.ps1` 先保存字典计数和两行探针的 ID、用户名/标题、散列指纹、金额和创建时间；执行 `docker compose restart db` 后，在运行任何复查测试之前对比原查询结果。前后完全一致。恢复到 healthy 约 **7.32 秒**。之后 `-VerifyOnly` 复查不会重插持久化探针，避免用补种掩盖数据丢失。

结构化证据 `docs/evidence/local/db-stage12.json`；完整 JDBC 重启回归日志 `.local/tmp/db-verify.log`。只比较测试密码散列的摘要，不记录 `.env` 值或数据库密码。

## 统一入口接口自测

`scripts/smoke-stage12.ps1` 在 `http://127.0.0.1:8080` 通过 Nginx 发起请求，共 **22 项全部通过**。

| 场景 | 项数 | HTTP 结果 |
| --- | ---: | --- |
| Vue 静态页面 | 1 | 200 |
| 三个服务的健康接口 | 3 | 200，且 JSON 只有 status |
| 两类字典 | 2 | 200 |
| 全部合法 SKU | 8 | 200，valid=true |
| 两类各自的瑕疵/配件互斥 | 2 | 422，两组错误均返回 |
| 跨品类 SKU、字段、选项 | 1 | 422，含三种明确错误码 |
| 手机缺项 | 1 | 422，9 项错误均有可补选值 |
| 过期字典 | 1 | 422 |
| 不兼容内存/硬盘 | 1 | 422 |
| 未支持品类 / 缺少品类 | 2 | 400 |

跨品类负例同时传入手机品类、笔记本 SKU、`laptop.cpu` 和手机容量字段中的 `laptop.disk.256`。后端返回 `valid=false`，错误包含 `INVALID_SKU`、`UNKNOWN_FIELD`、`INVALID_OPTION`，并提供当前品类的字段/选项补选值。

完整错误响应 `docs/evidence/local/cross-category-rejected.json`；22 项断言明细 `docs/evidence/local/http-stage12.json`，执行日志 `.local/tmp/http-stage12.log`。

## 源码与交付排除检查

- Git 已在根目录初始化，没有提交、推送或生成交付包。
- `git check-ignore` 确认实际 `.env`、`.local/`、`stage/`、`dist/`、`verify/`、`docs/evidence/local/`、根目录课程 PDF 全部排除；`.env.example` 可作为源码保留。
- `.dockerignore` 同样排除上述原件与缓存，并排除 target、node_modules、构建产物和常见凭据文件。
- `git check-attr eol -- db/init.sh mvnw` 均为 lf；文件字节检查无 CR、无 UTF-8 BOM。
- `scripts/check-source.ps1` 已实际执行通过；既有未跟踪源码不会被误报告为已提交。

## 遇到的失败日志与修复

下列是本次执行中确实出现的错误摘要，不把首次失败改写为一次成功。已修复的路径均重新执行了对应实际命令。完整最终成功日志留在 `.local/tmp/`；部分首次尝试日志已被成功重跑覆盖，以下摘录来自本次终端输出。

| 问题 | 实际错误摘录 | 修复与复验 |
| --- | --- | --- |
| 默认 Java 启动器 | PATH 中 `javapath/java.exe` 无版本输出，单独执行退出 1 | 使用现有 D:/JAVA_JDK，仅设进程 JAVA_HOME/PATH，实测 21.0.12 |
| 受限工具环境 | Docker 命名管道 permission denied；联网 DNS 失败；本机 HTTP 套接字被拒绝 | 在允许访问 Docker/网络的正常本机执行上下文重跑，无全局设置更改 |
| npm 解压后的入口 | `Cannot find module .../bin/node_modules/npm/bin/npm-cli.js` | 项目本地 shim 指向真实 npm-cli.js；npm ci、test、build 均通过 |
| PowerShell Maven 参数 | `Unknown lifecycle phase ".9.11"` | 对含点号的 `-D` 参数整体加引号；Wrapper 生成及实际构建通过 |
| 首次 openGauss 密码过长 | `password can't contain more than 32 characters` | 仅本地一次性凭据改为 28 位；样例与 init 限制改为 16–32 位 |
| openGauss 角色切换语义 | `Invalid username/password,set role denied` | 迁移由 omm 执行并显式 ALTER TABLE OWNER；失败事务不留迁移版本，重跑 APPLIED 两项成功 |
| 首次 JDBC 驱动包 | `No suitable driver found for jdbc:opengauss://...` | 改为官方 7.0.0-RC3-og 包；5 项真实 JDBC 测试与重启复验通过 |
| Vite 在受限 Windows 环境 | `EPERM: operation not permitted, realpath .../web/src/main.js` | 正常本机权限重跑，生产构建成功，实际 Edge 页面测试通过 |
| 干净构建前旧进程未停 | `Failed to delete ...identity-0.1.0-SNAPSHOT.jar: 另一个程序正在使用此文件` | 修正 JSON 时间戳比较为数值 Ticks，核对进程命令行后停止本项目 Java；重跑 clean verify 并复验启停 |
| npm ci 实际依赖告警 | `3 high severity vulnerabilities`，涉及 Vue / server-renderer 与 Vite | Vue 3.5.24 → 3.5.47、Vite 7.2.2 → 7.3.8，保持精确锁定；最终 audit 0，前端相关验证重跑通过 |

Mockito / JDK 的动态 agent 提示为非致命测试警告，没有通过跳过测试掩盖失败。数据库镜像启动日志包含非致命运行环境告警，最终以实际 SQL、真实 JDBC 和 healthy 状态判定可用。

## 完整源码目录树

省略 `.git` 内部文件、node_modules、target、web/dist、缓存和证据原件；被忽略的固定工作目录仍在本机预建。

```text
软件体系架构-大作业/
├─ AGENTS.md
├─ README.md
├─ pom.xml
├─ mvnw
├─ mvnw.cmd
├─ compose.yaml
├─ .env.example
├─ .gitattributes
├─ .gitignore
├─ .dockerignore
├─ .mvn/
│  ├─ jvm.config
│  ├─ maven.config
│  └─ wrapper/maven-wrapper.properties
├─ db/
│  ├─ init.sh
│  ├─ counts.sql
│  └─ migrations/
│     ├─ V001__service_tables.sql
│     └─ V002__catalog.sql
├─ data/catalog.json
├─ services/
│  ├─ identity/
│  │  ├─ pom.xml
│  │  └─ src/
│  │     ├─ main/
│  │     │  ├─ java/cn/edu/idle/identity/
│  │     │  │  ├─ IdentityApplication.java
│  │     │  │  └─ HealthController.java
│  │     │  └─ resources/application.yaml
│  │     └─ test/java/cn/edu/idle/identity/
│  │        ├─ HealthTest.java
│  │        └─ DatabaseIT.java
│  ├─ trade/
│  │  ├─ pom.xml
│  │  └─ src/
│  │     ├─ main/
│  │     │  ├─ java/cn/edu/idle/trade/
│  │     │  │  ├─ TradeApplication.java
│  │     │  │  ├─ HealthController.java
│  │     │  │  └─ catalog/
│  │     │  │     ├─ Catalog.java
│  │     │  │     ├─ CatalogService.java
│  │     │  │     ├─ CatalogController.java
│  │     │  │     ├─ SelectionRequest.java
│  │     │  │     ├─ ValidationResult.java
│  │     │  │     └─ ApiErrors.java
│  │     │  └─ resources/application.yaml
│  │     └─ test/java/cn/edu/idle/trade/
│  │        ├─ HealthTest.java
│  │        ├─ CatalogApiTest.java
│  │        └─ DatabaseIT.java
│  └─ ai/
│     ├─ pom.xml
│     └─ src/
│        ├─ main/
│        │  ├─ java/cn/edu/idle/ai/
│        │  │  ├─ AiApplication.java
│        │  │  └─ HealthController.java
│        │  └─ resources/application.yaml
│        └─ test/java/cn/edu/idle/ai/HealthTest.java
├─ web/
│  ├─ package.json
│  ├─ package-lock.json
│  ├─ .npmrc
│  ├─ index.html
│  ├─ vite.config.js
│  ├─ nginx.conf
│  ├─ proxy_params
│  └─ src/
│     ├─ main.js
│     ├─ App.vue
│     ├─ style.css
│     ├─ catalog.js
│     └─ catalog.test.js
├─ scripts/
│  ├─ env.ps1
│  ├─ toolchain.ps1
│  ├─ generate-catalog-sql.mjs
│  ├─ start-local.ps1
│  ├─ stop-local.ps1
│  ├─ test-db.ps1
│  ├─ verify-db.ps1
│  ├─ smoke-stage12.ps1
│  ├─ browser-stage12.mjs
│  └─ check-source.ps1
├─ docs/
│  ├─ acceptance-stage12.md
│  └─ evidence/
│     ├─ README.md
│     └─ local/                 忽略；JSON 原始验收证据，截图待人工采集
├─ .local/                     忽略；tmp/npm/maven/m2/tools/run
├─ stage/                      忽略；交付暂存
├─ dist/                       忽略；最终包
├─ verify/                     忽略；独立解包复验
├─ .env                        忽略；本地专用数据库凭据
└─ 根目录课程 PDF              忽略；仅作参考
```

人工截图清单及可直接执行的命令见 [证据清单](evidence/README.md)。本次未采集截图，未接入真实 API Key，未断网测试。
