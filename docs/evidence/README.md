# 人工截图清单

阶段 6/7 的构建、双品类交易、并发、故障隔离、恢复与真实联网取证清单见 [阶段 6/7 操作手册](../manual-stage67.md#人工截图和录像)。本轮自动输出已保存到 `local/`；截图与录屏尚需本人采集。

阶段 3 的两条交易流程、分步 PowerShell 命令与截图建议见 [阶段 3 实测手册](../manual-stage3.md)。当前迁移数量为 3，根聚合包含三个服务及 common 共享库。以下保留阶段 1/2 的历史取证顺序，页面选项表单现在从“发布闲置”进入。

截图、录屏请由本人在本机完成，保存到 `docs/evidence/local/`。以下文件名为建议名称，尚未自动生成截图。该目录整体不入 Git 和 Docker 构建上下文；后续若要交付截图，先逐张脱敏，再拷贝到单独的交付证据目录。

不要打开或拍到 `.env`、数据库密码、实际 API Key；不要用完整 `docker inspect` 或 `docker compose config` 输出作截图。下方命令只打印状态、版本、已知测试数据和计数。

## 环境与工程骨架

1. **`01-toolchain.png`**：在项目 PowerShell 执行下列命令，截图 Docker Client/Server、Linux 引擎、Git、JDK、Node、Maven/npm 版本。输出较长时分为 `01a` / `01b`。

   ```powershell
   . ./scripts/env.ps1
   ./scripts/toolchain.ps1
   ```

2. **`02-project-tree.png`**：IDE 打开项目根目录，展开 `.mvn`、三个服务的 `src`、`web/src`、`db/migrations`、`data`、`scripts` 和 `docs`。隐藏 `.env` 与缓存内容。目录职责可引用 README 的目录树。

3. **`03-services-health.png`**：先确认已运行 `./scripts/start-local.ps1`，再截图三个仅返回 `status` 的健康接口和启动日志摘要。

   ```powershell
   'auth','trade','ai' | ForEach-Object {
       [pscustomobject]@{Service=$_; Status=(Invoke-RestMethod "http://127.0.0.1:8080/api/$_/health").status}
   }
   Get-Content .local/run/identity.log -Tail 5
   Get-Content .local/run/trade.log -Tail 5
   Get-Content .local/run/ai.log -Tail 5
   ```

## 数据库初始化、权限与持久化

4. **`04-db-init-twice.png`**：截图两次初始化均退出成功，第二次显示 SKIP，迁移为 2、字典版本为 1、SKU 为 8、字段为 18、选项为 57。

   ```powershell
   docker compose exec -T db bash /project-db/init.sh
   docker compose exec -T db bash /project-db/init.sh
   docker compose ps
   docker inspect --format '{{range .Mounts}}{{println .Type .Destination .RW}}{{end}}' (docker compose ps -q db)
   ```

   挂载应显示 `/project-db false`（只读）和 openGauss 的持久化 volume。

5. **`05-jdbc-permissions.png`**：执行 `./scripts/test-db.ps1`，截图两个 `DatabaseIT` 的通过记录。identity 为 2 项，trade 为 3 项；源码断言跨 schema 读取、写入、建表和访问迁移元数据全部返回 SQLSTATE 42501。可同时展示 `DatabaseIT.java` 的权限断言，不展示 `.env`。

6. **`06-db-persistence.png`**：打开已生成的 `docs/evidence/local/db-stage12.json`，截图 `passed`、`before` / `after`、恢复耗时和 `verifiedWithoutReseeding`。探针仅为本次测试账号与商品，不是真实业务账号。若需重新取证：

   ```powershell
   ./scripts/verify-db.ps1
   Get-Content docs/evidence/local/db-stage12.json
   ```

   该脚本会重启本项目 db；先比较原记录指纹，再进行不补种的 JDBC 复查，不删除命名卷。

## 两类完整选项与错误展示

7. **`07-phone-form.png`**：浏览器打开 `http://127.0.0.1:8080`，选择手机的品牌、型号、容量、成色、电池、维修、瑕疵、配件。建议选“维修未知”“边框磕碰”“数据线”，点击“校验商品选项”，拍到完整表单、匹配 SKU、字典版本与 HTTP 200。可用浏览器自带的整页截图功能，人工操作。

8. **`08-laptop-form.png`**：切换笔记本，确认手机字段与旧选项消失；选择一组合法 CPU/内存/硬盘、成色、续航、键盘、瑕疵、配件。建议键盘选“未知”，点击校验，拍到完整表单与 HTTP 200。另可拍下切换内存后不兼容硬盘被清空的状态。

9. **`09-missing-options.png`**：清空重填后点“校验商品选项”，截图前端缺项和可补选值；再点“直接检查后端”，截图后端 HTTP 422 的字段错误与可补选值。

10. **`10-cross-category-rejected.png`**：执行下列命令，截图 `cross-category combination rejected HTTP 422`，并展示 JSON 中 `INVALID_SKU`、`UNKNOWN_FIELD`、`INVALID_OPTION` 和 `allowedValues`。该响应由真实 Nginx → trade 接口返回，不需要修改正常页面状态。

    ```powershell
    ./scripts/smoke-stage12.ps1
    Get-Content docs/evidence/local/cross-category-rejected.json
    ```

## 构建与回归输出

11. **`11-build-and-tests.png`**：截图后端 BUILD SUCCESS、前端生产构建和测试通过统计。现有日志在 `.local/tmp/maven-final.log`、`.local/tmp/web-test.log`、`.local/tmp/web-build.log`；JDBC 重启复验日志在 `.local/tmp/db-verify.log`。若重跑 `clean verify`，先停止 Java，避免 Windows JAR 文件占用。

    ```powershell
    ./scripts/stop-local.ps1
    ./mvnw.cmd -B -ntp "-Dmaven.repo.local=$projectRoot/.local/m2" clean verify
    npm.cmd --prefix web test
    npm.cmd --prefix web run build
    ./scripts/start-local.ps1
    ./scripts/smoke-stage12.ps1
    npm.cmd --prefix web run test:browser
    ```

浏览器自动验收仅读取和操作 DOM，不生成截图、录屏或访问外部模型 API。留存后逐张检查脱敏，截图本身不作为“已实现注册、发布、下单”等后续阶段功能的证据。
