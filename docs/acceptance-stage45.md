# 阶段 4/5 实现与验收记录

验收日期：2026-12-07，Windows 11、PowerShell 7、JDK 21、Docker Desktop Linux 引擎。本次范围以用户明确列出的阶段 4/5 要求为准；根目录实施方案第 5、6 页作为背景参考，未执行附件中后续封包、云部署、截图录屏等步骤。

## 阶段 4：模拟定价

`data/mock-prices.csv` 包含要求的八列和 17 条模拟记录。`mock-prices-metadata.json` 固定 `sampleVersion=2026.12.06-v1`、`asOf=2026-12-06`、`source=SIMULATED`，与 CSV 一起打入 trade JAR。持久源为独立 CSV，trade 启动时原子、幂等导入只读内存存储；不读写真实订单表，也不依赖历史业务订单生成行情。本次没有改写已应用的 V001–V003 迁移；V001 预留的 `trade.mock_samples` 表未用于此只读快照实现。

导入以 `(sample_version,sample_id)` 去重：内容完全相同的重复记录不增加样本数；同键内容冲突则整个导入失败，避免输入顺序影响结果。报价只读取元数据指定版本。匹配品类、完整 SKU、成色 ID、瑕疵组，时间窗口闭区间为 `2026-09-08` 至 `2026-12-06`，不使用系统当前日期。金额必须为 1～100000000 的整数分；空、负、零、小数、溢出及超界金额不纳入统计。

| 严重档 | 手机选项 | 笔记本选项 |
| --- | --- | --- |
| NONE | 未发现明显瑕疵 | 未发现明显瑕疵 |
| COSMETIC | 屏幕划痕 | 外壳划痕 |
| STRUCTURAL | 边框磕碰 | 转轴松动 |
| FUNCTIONAL | 摄像头故障 | 屏幕亮点 |

多选瑕疵按以上显式顺序取最严重组，仍在文案中保留每一项具体瑕疵。SKU 的配置包含内存/硬盘，不会合并另一配置的样本。未选定的电池、配件等字段不扩大报价匹配范围；这些事实仍完整用于草稿。

金额升序后采用零起点 `(n-1)*p` 线性插值。实现用整数权重在分上计算；若最终插值恰有不足 1 分的小数，仅在输出整数分时 HALF_UP。少于 5 条时三个价格字段明确为 JSON null。页面只在显示或卖家主动采用建议价时四舍五入到元。

| 固定数据 | count | medianFen | q25Fen | q75Fen |
| --- | ---: | ---: | ---: | ---: |
| iPhone 13 / 128 GB，近新，NONE；另提供同金额 STRUCTURAL 演示组 | 5 | 170000 | 165000 | 175000 |
| MacBook Air M1 / 8 GB / 256 GB，近新，NONE | 5 | 300000 | 280000 | 320000 |
| MacBook Air M1 / 16 GB / 512 GB，近新，NONE | 2 | null | null | null |

自动断言还覆盖 4 vs 5 条、重复 ID、跨版本同 ID、重复导入、内容冲突时原子拒绝、未来日期、快照前第 89/90 天、无效金额、不同品类/SKU/成色/瑕疵组，以及偶数样本和非整数位置的插值。

## 阶段 5：事实、文案与 Agent

| 接口 | 保护方式 | 行为 |
| --- | --- | --- |
| `POST /internal/facts` | 后端 `X-Internal-Token` | 复用现有字典校验，解析选项标签、完整事实、最严重瑕疵组和选项模板 |
| `POST /internal/quotes` | 后端 `X-Internal-Token` | 接收 `{catalogVersion,category,skuId,condition,defectGroup}`，返回统计与匹配条件 |
| `POST /api/ai/drafts` | 原有 JWT 与 identity HTTP 核验 | 先向 trade 解析事实，再请求模型 JSON；失败返回明确标记的模板草稿 |
| `POST /api/ai/quotes` | 原有 JWT 与 identity HTTP 核验 | 只读 `get_mock_quote`，最多一轮工具、两次模型请求；失败按原条件直查统计 |
| `POST /api/trade/drafts/template` | 原有 JWT 与 identity HTTP 核验 | ai 整体不可用时，直接按完整选项生成模板 |
| `POST /api/trade/quotes` | 原有 JWT 与 identity HTTP 核验 | ai 整体不可用时，按原选项直接取得相同统计 |

ai 和公开降级接口均接收原有选择契约 `{category,catalogVersion,skuId,selections}`。缺项或非法组合返回 422 和可补选值，先于任何模型请求。内网接口还会校验字典版本、SKU、成色和瑕疵组；Nginx 对 `/internal/` 返回 404。当前宿主机 Java 为适配 Docker Desktop `host.docker.internal` 保留原有监听方式，内部令牌不会发送给浏览器；应用 Compose 留在阶段 6。

模型客户端固定通过 HTTPS 调用官方 `/chat/completions`，密钥和模型由环境变量注入，默认 `deepseek-flash`。草稿明确请求 `response_format.type=json_object`，提示词包含 JSON 示例及完整事实。响应必须严格只有 title/description 字符串，标题最多 160 字、详情最多 4000 字，拒绝重复 JSON 键与尾随 JSON。为严格保证事实不被改写，模型必须逐句保留全部选项事实，只允许选定的中性连接句和标题后缀；这种受限生成会把自由扩写或额外承诺降级为模板。未知保持未知，所有瑕疵和配件必须保留。

Agent 工具声明不包含任何写操作。JSON Schema 对每个参数给出本次条件唯一 enum，执行前再比较完整匹配条件，不采信其他配置或扩大的条件。工具结果以原 `tool_call_id` 回传；第二次请求设置 `tool_choice=none`，再次调用工具会降级。第二次失败时复用已取得的统计，不重复调用 trade。价格卡对象直接使用 trade 返回值，模型只在受限范围内生成文字解释，不得提供或覆盖金额。样本不足在所有降级路径中仍保持 null。

当前提示词版本 `draft-facts-v1` / `quote-readonly-v2`；初次真实联调的旧 Agent 版本为 v1，历史记录保留。v2 在工具返回后追加本次适用的说明 JSON，排除两种示例造成的选择歧义，并容忍说明字符串首尾空白；额外价格字段、虚构金额、承诺仍会降级。同一 UUID requestId 通过响应头、ai、模型请求及 trade 串联；日志记录模型、版本、思考模式、固定事件、匹配条件、统计、来源、原因码与耗时，不记录 API Key、Authorization、完整模型正文或用户账号凭据。默认模型连接超时 2 秒、单次请求超时 8 秒，trade 单次超时 3 秒，不做模型自动重试。

发布页新增草稿和参考价按钮、明确来源标签、预览后采用、模拟样本条数/区间/快照/版本。生成过程不禁用手动发布；迟到响应不会覆盖已切换的选项。改价、改文案或改选项都会清除旧确认，最终勾选确认并点击发布才调用交易接口。

## 自动验收结果

| 检查 | 实际命令或产物 | 结果 |
| --- | --- | --- |
| 全模块构建与单元测试 | Maven `clean verify`，随后实际 JDBC 的 `-Pdb-it verify` | 首轮 74 项单元测试全通过，三个可执行服务 JAR 成功打包；后续真实联调新增 4 项，当前报告合计 78 项通过 |
| 实际 openGauss 集成 | `./scripts/test-db.ps1` | 20 项全通过，含原账号/schema 权限和 15 项交易事务/并发测试 |
| 模型替身 | `AiApiTest`，本机 HTTP 服务，无真实 Key | 首轮 40 项通过，后续新增 4 项后共 44 项通过，覆盖真实序列化、空 JSON、超时、事实违规、参数不匹配、调用预算、样本不足与降级 |
| 正文停滞超时 | `DeepSeekTimeoutTest` | 响应头已成功、正文停滞时仍在截止时间内取消并返回 MODEL_TIMEOUT |
| 前端单元测试 | `npm.cmd --prefix web test` | 13 项全通过 |
| 前端生产构建 | `npm.cmd --prefix web run build` | 成功，15 个模块 |
| 固定替身浏览器 | `node scripts/browser-stage45.mjs` | 7 项全通过，实际 Vue 生产文件、DOM 断言、无截图 |
| 实际阶段 4/5 HTTP | `smoke-stage45.ps1 -CheckOfflineAi` | 24 项全通过，真实 Nginx/Java，API Key 显式禁用 |
| ai 整体停止 HTTP | `smoke-stage45.ps1` | 13 项全通过，内部路由 404，公开降级仍鉴权 |
| ai 整体停止浏览器 | `node scripts/browser-stage45-live.mjs` | 3 项全通过，真实 502 后取得模板和统计，以 189937 分成功发布一条本机验收商品 |
| 原阶段 3 HTTP / 浏览器 | `smoke-stage3.ps1` / `browser-stage3.mjs` | 42 / 15 项全通过 |
| 源码卫生 | `check-source.ps1` | 排除目录、Shell LF/BOM、字典 SQL 一致性通过 |

停止 ai 的实测同时核对 identity/trade PID 未改变。最初验收结束时恢复为 `-OfflineAi`；后续真实验收结束后，三个服务与 8080 入口保持正常，ai 使用用户配置的本机密钥，思考模式关闭。本机离线验收创建了测试账号与课程验收商品；本次真实模型验收只创建验收账号，没有发布商品或订单。没有推送、封包或自动截图录屏。

日志与脱敏 JSON 位于忽略目录：

- `.local/tmp/stage45-db-build.log`：最初完整构建、74 项单元测试与 20 项 JDBC 集成输出。
- `.local/tmp/deepseek-acceptance-fix-build.log`：真实联调修复后的 ai/common 构建与 48 项单元测试输出。
- `services/*/target/surefire-reports/`、`failsafe-reports/`：JUnit 明细。
- `.local/tmp/stage45-web-test.log`、`stage45-web-build.log`、`stage45-browser.log`、`stage45-live-browser.log`：前端与浏览器输出。
- `docs/evidence/local/browser-stage45.json`、`browser-stage45-live.json`、`smoke-stage45.json`、`summary-stage45.json`：脱敏验收结果。

## 调试期间的失败与修复

以下失败均已排除，最终构建和验收为通过。保留事实，避免把第一次失败省略成“一次全绿”。

| 失败输出 | 原因与修复 |
| --- | --- |
| `could not open (5) pipe ... javatool ... load`；Mockito 处挂起 | Windows 沙箱禁止本机 attach 管道，停止该测试会话后在沙箱外运行 Maven；未修改系统全局设置 |
| `QuoteServiceTest...:81 expected true but was false` | 测试把字典真实标签“维修情况”写成“维修史”；修正标签后全部断言通过，首次失败见 `.local/tmp/stage4-build.log` |
| `Unable to rename ... trade-0.1.0-SNAPSHOT.jar ... .jar.original` | 旧服务占用 JAR；停止项目记录的旧进程后重建，数据库卷保留 |
| `EPERM ... realpath ... web/src/main.js` | Vite 在 Windows 沙箱内的路径权限限制；改在沙箱外进行实际生产构建 |
| `proxy_connect_timeout directive is duplicate in /etc/nginx/proxy_params:5` | AI 专用超时与 include 中旧配置重复；把普通超时移至 server 层并为 AI 覆盖，加入完整入口健康检查后验证成功 |
| `DeepSeekTimeoutTest ... execution timed out after 1000 ms` | JDK 原有超时未限制已经返回响应头后的正文停滞；改为异步完整响应加明确截止时间，并在到期或中断时取消未完成请求，模型和 trade HTTP 客户端共用此实现；首次失败见 `.local/tmp/stage45-body-timeout.log` |

## 真实联网验收

2026-12-07，用户填写密钥后明确要求由 Codex 执行验收，并关闭思考模式。发现密钥实际填写在 `.env.example`，因此在不显示密钥的情况下转存到已被 Git 忽略的 `.env`，样例恢复为空值；原数据库配置保留。客户端每次请求都显式设置 `thinking.type=disabled`，没有发送密钥到其他主机，也没有将密钥写入日志或脱敏证据。

首次四项业务请求中，两类草稿和笔记本 Agent 成功；手机 Agent 工具与统计均成功，但最终文字说明未通过原逐字校验，按设计返回 `STATISTICS / EXPLANATION_INVALID`，没有把它记为真实 Agent 成功。说明正文未记录，因此不臆测其具体差异。为改善契约遵循，在第二次模型请求中追加已由统计决定的说明 JSON，提升提示词版本到 v2；保持价格数值、字段与承诺校验，新增首尾空白及三类违规响应回归。ai/common 的 48 项测试全部通过，包含 `AiApiTest` 44 项。

随后只复验两类定价，未重复已通过的草稿调用。最终结果如下，价格均为 trade 的 SIMULATED 统计：

| 场景 | 来源 | 请求编号 | 耗时 | 结果 |
| --- | --- | --- | ---: | --- |
| 手机草稿 | AI / draft-facts-v1 | 20567b7b-0530-42fe-a6ba-d0c711c52587 | 1411 ms | 型号、维修未知、边框磕碰与数据线保留 |
| 笔记本草稿 | AI / draft-facts-v1 | f317f533-bbeb-4c7b-8051-9823e4ce6ab8 | 1115 ms | 型号、配置与键盘未知保留 |
| 手机定价复验 | AI_TOOL / quote-readonly-v2 | 830fcd5a-220b-4a3f-b864-eff8780df9c4 | 1901 ms | count=5，170000 分，区间 165000～175000 分 |
| 笔记本定价复验 | AI_TOOL / quote-readonly-v2 | b481d98c-ae52-44f8-94eb-87520d751b8f | 2271 ms | count=5，300000 分，区间 280000～320000 分 |

模型均为 `deepseek-flash`。最初 6 次模型请求，加上修复后定向复验的 4 次，共观察到 10 次模型请求；服务内仍无自动重试，每次 Agent 仍最多两次模型请求、一轮工具调用。复验的四次模型请求日志均明确记录 `thinking=disabled`，固定 HTTP 替身也验证了两个请求阶段的实际请求体。

`docs/evidence/local/deepseek-real.json` 汇总最终四项结果；`deepseek-real-initial.json` 保留首次失败，`deepseek-quotes-recheck.json` 保存定向复验。初次完整服务追踪保存在 `.local/tmp/deepseek-real-first-run-trace.log`，新版追踪在 `.local/run/ai.log`。所有材料均无密钥或登录令牌。

未来再次执行的命令与每次最多 6 次模型请求的预算见 [人工验收手册](manual-stage45.md)。默认验收脚本不自动重试，降级不计为真实 AI 成功。
