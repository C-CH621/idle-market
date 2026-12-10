# 阶段 4/5 人工验收

在 Windows PowerShell 7 的项目根目录执行。真实 API Key、截图、录屏及外网断开操作由本人完成。这里的模型配置仅为占位示例，不能把真实密钥贴到聊天、命令参数、截图或验收 JSON 中。本阶段不改 Docker 全局设置，不推送代码。

## 固定模型替身自动验收

```powershell
# 在 PowerShell 中进入项目根目录
. ./scripts/env.ps1
./scripts/test-stage45.ps1
```

Java 测试直接使用本机 HTTP 模型替身，覆盖真实 HTTP 请求格式、空 JSON、非法字段、未知状态被改写、漏写瑕疵/配件、过长文案、超时、工具参数不匹配、额外工具调用、样本不足、模板与直接统计降级。同一套 Vue 生产文件通过固定 API 替身做 DOM 检查，无自动截图或录屏。

Windows 正在运行的 JAR 会被占用。需要重新打包或执行实际 JDBC 回归时，先停止项目 Java/Nginx，数据库及命名卷保留：

```powershell
./scripts/stop-local.ps1
./scripts/test-stage45.ps1 -WithDatabase
./scripts/start-local.ps1 -OfflineAi
./scripts/smoke-stage45.ps1 -CheckOfflineAi
```

`-OfflineAi` 强制新启动的 ai 不使用外部密钥；它不会替换已经运行的 ai 进程。如需切换模式，先 `./scripts/stop-local.ps1 -Service ai`。`test-stage45.ps1` 默认用 Maven `test`，不会重打包运行中的 JAR；`-WithDatabase` 会额外调用原有实际 JDBC 验收，因此需要上面的停服步骤。

## 本地 .env 配置

保留现有数据库密码与 JWT 配置，只在本机 `.env` 中补齐以下行。不要用 `.env.example` 覆盖已有 `.env`，不要提交或封包真实 `.env`。

```dotenv
DEEPSEEK_API_KEY=REPLACE_WITH_YOUR_OWN_KEY
DEEPSEEK_MODEL=deepseek-flash
DEEPSEEK_TIMEOUT_MS=8000
INTERNAL_API_TOKEN=
```

本人用编辑器把 `REPLACE_WITH_YOUR_OWN_KEY` 替换成自己的真实密钥，值不要加引号，也不要在该行末尾写注释。`INTERNAL_API_TOKEN` 留空时，脚本会在忽略目录 `.local/run/internal.secret` 中生成并保留专用服务令牌，ai 和 trade 共用它。真实密钥只由 ai 的环境变量读取；前端接收不到密钥。

```powershell
notepad.exe .env
# 代码还未构建时用 start-local.ps1 -Build；已构建则只需重启 ai 载入新环境
./scripts/stop-local.ps1 -Service ai
./scripts/start-local.ps1
```

生产客户端固定请求 `https://api.deepseek.com/chat/completions`，不开放任意模型网关配置；默认 `deepseek-flash`，关闭 thinking，草稿使用 `response_format: {type: "json_object"}`。连接超时 2 秒，默认每次模型请求总超时 8 秒；访问 trade 的每次请求超时 3 秒。Agent 最多一轮工具、两次模型请求，无自动模型重试。Nginx 的 AI 读超时和页面 AI 等待上限均为 25 秒；保持默认模型超时即可覆盖两次请求的预算。

参考本次实现核对过的 [DeepSeek Chat Completions 文档](https://api-docs.deepseek.com/api/create-chat-completion/)、[JSON Output](https://api-docs.deepseek.com/guides/json_mode/) 和 [Tool Calls](https://api-docs.deepseek.com/guides/tool_calls/)。当前提示词版本为 `draft-facts-v1`、`quote-readonly-v2`。v2 在工具返回后追加本次适用的说明 JSON，继续严格禁止模型提供或覆盖价格；只容忍说明字符串首尾空白。每次模型请求日志都明确记录 `thinking=disabled`。

## 一次手机 + 一次笔记本真实联网场景

下列命令由本人执行，会访问付费模型。每个品类各请求一次草稿和一次 Agent；每个 Agent 最多两次模型请求，因此两个场景合计最多 6 次模型请求，不自动重试，不自动发布商品或订单。

```powershell
./scripts/test-deepseek.ps1 -RunReal
Get-Content -Raw docs/evidence/local/deepseek-real.json
```

排查问题后可只复验选定操作，避免重复已通过的付费请求；这不会自动重试，输出独立文件：

```powershell
./scripts/test-deepseek.ps1 -RunReal -Categories phone,laptop -Operations quotes -EvidenceName deepseek-quotes-recheck.json
```

2026-12-07 的首次真实验收与定向复验已在用户明确授权下执行，最终结果见验收记录；初次手机说明降级保留在独立历史 JSON 中。

脚本从实时字典取 ID，使用以下场景：

| 场景 | 原始选项 | 必须看到的结果 |
| --- | --- | --- |
| 手机 | iPhone 13 / 128 GB、近新、未知维修、边框磕碰、数据线 | 草稿保留维修未知、磕碰和配件；价格 count=5、medianFen=170000、q25Fen=165000、q75Fen=175000 |
| 笔记本 | MacBook Air M1 / 8 GB / 256 GB、近新、键盘未知、未发现明显瑕疵 | 草稿保持型号/配置与键盘未知；价格 count=5、medianFen=300000、q25Fen=280000、q75Fen=320000 |

真实成功的草稿必须为 `generationSource=AI`，Agent 必须为 `generationSource=AI_TOOL`；模板和直接统计只算降级，不算真实 AI 成功。若因超时、HTTP 错误或事实校验返回降级，脚本仍会完成另一个品类的场景，在最后返回失败并保存原因码；修改环境或提示词后再由本人决定是否重试。不会把失败伪记为联网成功。

脱敏记录只保存 requestId、实际配置模型名、提示词版本、耗时、来源、原因码和工具统计。查看同一编号的本机日志，不要输出整个进程环境或 `.env`：

```powershell
$requestId = 'REPLACE_WITH_A_REQUEST_ID_FROM_THE_REDACTED_JSON'
Select-String -LiteralPath .local/run/ai.log,.local/run/trade.log -SimpleMatch $requestId
```

再打开 [本机发布页](http://127.0.0.1:8080/#publish) 人工检查：点击草稿按钮后先出现预览，点击“采用草稿”才填入编辑框；点“AI 模拟参考价”显示“模拟样本”、建议价、区间、实际条数、快照和版本。点击“采用建议价”以后仍可手动改价；修改文字、价格或选项会清除旧确认。核对后勾选确认，点击发布才调用交易接口。

## 停掉整个 ai 后检查降级

只停止脚本记录的 ai 进程，identity、trade、Nginx、数据库及原有数据均保留。无需断开宿主机网络。

```powershell
./scripts/stop-local.ps1 -Service ai
./scripts/smoke-stage45.ps1
```

在发布页重新选择手机场景，点击“AI 一键生成草稿”，应通过 trade 返回醒目的“模板草稿”，且维修未知、边框磕碰、数据线均保留。点击参考价应显示“模拟样本 · 仅供参考”和“直接统计”，仍为 1700 元、1650～1750 元、5 条。手工将售价改成另一金额并确认，应可照常发布。不要把模板标记截图作为真实 AI 生成的证据。

切换笔记本为 `MacBook Air M1 · 16 GB / 512 GB`，其余选项为近新、未发现明显瑕疵，参考卡应显示实际 2 条、暂无参考价，不出现“采用建议价”按钮；售价编辑框仍可填写。

```powershell
# 检查完恢复 ai；保留已填写的 .env 配置
./scripts/start-local.ps1
# 若只想继续验证不联网行为，则先停 ai 再以 OfflineAi 启动
```

截图与录屏由本人采集，建议分别保留“真实 AI 草稿”“模拟价格卡”“模板草稿”“2 条不足”“手动售价发布成功”。采集前隐藏密钥编辑器与含令牌的请求头；原件存 `docs/evidence/local/`，该目录整体被 Git 与 Docker 上下文排除。
