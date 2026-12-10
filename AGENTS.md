# 项目协作约束（二手闲置交易平台）

## 1. 环境与目录规范
- 项目根目录为当前仓库/解压目录，脚本通过 `$PSScriptRoot` 自动定位，不要求固定在桌面路径。
- 开发环境：Windows 11 + PowerShell + Docker Desktop（Linux 容器引擎）。
- 缓存与临时目录统一收敛在项目 `.local/` 下：
  - `TEMP` / `TMP` -> `.local/tmp`
  - `npm_config_cache` -> `.local/npm`
  - `MAVEN_USER_HOME` / `-Dmaven.repo.local` -> `.local/maven` 或 `.local/m2`
- 固定目录职责：
  - `services/identity`、`services/trade`、`services/ai`：三个 Java 微服务（由根 `pom.xml` 聚合）
  - `web/`：Vue 3 + Vite 前端工程与 Nginx 入口配置
  - `db/`：openGauss 初始化脚本 `init.sh` 与版本化 SQL
  - `data/`：商品选项字典 `catalog.json` 与模拟成交样本 `mock-prices.csv`
  - `scripts/`：冒烟回归、包校验与发布辅助 PowerShell 脚本
  - `docs/` 与 `docs/evidence/local/`：文档与脱敏验收材料
  - `stage/`、`dist/`、`verify/`：暂存封包、最终压缩包、独立解包复验目录

## 2. 架构与编码红线
- 所有容器镜像与 Dockerfile 目标平台统一声明为 `linux/amd64`。
- 所有 `.sh` 脚本必须保持 LF 换行（受 `.gitattributes` 约束），严禁写入 CRLF。
- 数据库表按服务归属隔离到独立 schema（`identity`、`trade`），各服务使用独立 JDBC 账号，仅访问自身 schema，禁止跨 schema 直连查表，跨服务数据交互一律走 HTTP 接口。
- 涉及金额计算一律使用“人民币分（整数）”，页面展示再四舍五入到元。
- 严禁将真实 `.env`、`DEEPSEEK_API_KEY`、云端凭据、`.local/`、`stage/`、`dist/`、`verify/` 或根目录课程 PDF 写入 Git 或打入交付包。

## 3. 交付与验收习惯
- 每次完成代码变更后，必须执行对应模块的实际构建、单元测试或接口验证命令，并如实报告结果与失败日志。
- 涉及真实 API Key、截图、录屏或断网操作时，只提供脱敏占位配置与可直接执行的命令，提醒由人工完成。
- 命令行优先给出标准 PowerShell 命令；不要擅自执行 `git push` 或修改宿主机的全局 Docker 设置。