# 阶段 3：账号与交易验收记录

2026-12-07，本机 Windows / PowerShell 7 / Docker Desktop Linux 引擎。阶段范围以本次用户要求及根 `AGENTS.md` 为准；课程 PDF 第 4 页仅作背景参考，没有据此扩大到外部 AI 调用、后续部署或压测阶段。

## 实现结果

| 范围 | 已实现行为 |
| --- | --- |
| identity | `POST /api/auth/register` / `login`；BCrypt cost 12 加盐散列；规范化唯一用户名；JWT 默认 7200 秒；`GET /api/auth/me` 核验数据库中的账号与签名身份 |
| 公共认证 | `services/common` 为普通 Java 库，供三个微服务导入同一安全配置；限定 HS256，核验签名、issuer、audience、exp、iat、nbf、规范 UUID subject 和 username；trade / ai 通过 identity HTTP API 核验账号存在性及身份一致性 |
| 商品发布 | JWT 决定 sellerId；复用字典版本、必填、单多选、互斥和 SKU 兼容校验；保存字段选项 ID、标签快照、字典版本、标题、详情和整数分售价；201 返回 listingId |
| 检索 / 详情 | `GET /api/trade/listings` 支持品类、关键字及 limit/offset，只返回在售；`GET /api/trade/listings/{id}` 返回已保存快照与最新状态 |
| 下单 | `POST /api/trade/orders` 接收 listingId 与 Idempotency-Key；同买家同键的历史查询先于商品状态检查；首次 201，重放同商品 200 原单号，同键异商品 409，另一买家抢购锁定商品 409；禁止自购 |
| 状态机 | 先锁商品、再锁订单，核对操作者、PENDING 状态及 locked_order_id；买家 complete 得到 COMPLETED/SOLD；买卖双方可取消待确认订单并释放为 ON_SALE；历史订单不可再次转换 |
| 页面 | 注册登录、字典表单手动发布、品类/关键字检索、快照详情、下单、分页我的订单、买入/卖出视角、确认成交与取消；sessionStorage 按标签页保存登录及下单请求键 |

`ai` 新增受保护的 `GET /api/ai/session`，用于独立验收 JWT 与账号核验，不调用任何模型或外部 API。

## 数据库事务与约束

沿用 V001 的 `UNIQUE (buyer_id,idempotency_key)` 和商品待确认/已完成订单的部分唯一索引 `one_active_order_per_listing`。新增 V003 约束商品状态与锁定订单号的一致性，以及检索和我的订单索引。V001/V002 原文不变，迁移校验和已核对；本机迁移数现在为 3，字典仍为 1 版本、8 SKU、18 字段、57 选项。

下单使用 `TransactionTemplate` 与真实 JDBC `READ_COMMITTED` 事务：查幂等历史 → 读取商品并拒绝自购 → `UPDATE ... WHERE status='ON_SALE' AND locked_order_id IS NULL` → 插入待确认订单。条件更新失败后再次查本买家的幂等记录，以接收刚提交的并发重放；插入撞到唯一约束时先退出并回滚完整事务，再读取成功请求的历史订单。无进程内互斥锁，不依赖单实例内存实现幂等。

状态转换在同一事务内检查并更新两行；任一条件更新失败会回滚先前更新。取消保留订单和幂等键，后来重新购买必须产生新订单号；取消键的重放仍返回历史取消订单。SOLD 商品保留最终成交订单 ID。跨服务无数据库外键、无跨 schema 查表，两个 JDBC 账号仍保持原有权限隔离。所有金额均为 BIGINT 整数分，接口拒绝浮点金额。

## 实际执行与通过结果

| 检查 | 命令 | 最终结果 |
| --- | --- | --- |
| 后端构建 / 单元 | `./scripts/test-db.ps1` 内执行 Maven `-Pdb-it verify` | 5 个聚合构件 BUILD SUCCESS，25 项单元测试通过 |
| 真实数据库集成 | 同上 | 20 项通过：原 schema/持久化/金额测试 5 项，TradingIT 15 项 |
| 前端单元 | `npm.cmd --prefix web test` | 10 项通过，含精确金额换算与按账号/商品保留重试键 |
| 前端生产包 | `npm.cmd --prefix web run build` | Vite 生产构建成功 |
| 阶段 3 HTTP | `./scripts/smoke-stage3.ps1` | 42 项通过，Nginx → 三服务 → openGauss |
| 阶段 3 浏览器 | `npm.cmd --prefix web run test:browser:stage3` | 本机 Edge 三个隔离会话，15 项通过，无 JavaScript 错误 |
| 分步演示 | `demo-stage3.ps1` 的 Setup 及各交易步骤 | 12 次命令调用通过，含同键重放、两次 Verify 和买家 B 最终确认 |
| 阶段 1/2 回归 | `smoke-stage12.ps1` / `npm.cmd --prefix web run test:browser` | 22 项 HTTP、11 项浏览器检查通过 |
| 源码约束 | `./scripts/check-source.ps1`；PowerShell Parser | 忽略规则、Docker 上下文、LF/BOM、字典 SQL 一致性和脚本语法通过 |
| 最终全库一致性 | trade_app 正常 JDBC 登录，只读聚合查询 | 重复活跃订单 0、商品锁定关系错误 0、重复买家幂等键 0；三个健康接口均为 UP |

集成测试使用 openGauss 的 trade_app 账号与生产事务管理器；不使用 H2 模拟订单并发。身份注册单元测试使用隔离的 H2 表；跨服务真实身份边界由上述 HTTP 检查覆盖。集成测试只清理自身随机生成的商品与订单，保留阶段 2 探针和已有业务数据。

核心 TradingIT 覆盖：首次 201；重放 200 同号；同键异商品 409；锁定商品的第二买家 409；取消后另一个买家新订单；完成后拒绝再转换；越权与自购；旧取消订单不能释放新锁；锁定订单号不一致拒绝操作；插单异常回滚锁；释放失败回滚订单；8 个同键并发；不同买家并发；同键异商品并发回滚失败方；完成/取消并发仅一次成功；商品快照、全品类检索及输入校验。

trade / ai 各自通过真实 HTTP 拒绝：缺失令牌、篡改令牌、过期令牌、签名正确但账号不存在、签名正确但 username 与真实账号不一致。公共验签单元测试还覆盖无签名、错误密钥、缺失有效期、错误 issuer/audience、非法 subject 和未来时间。

## 两条端到端结果与记录位置

浏览器完整跑通：卖家发手机 → 买家 A 搜索下单 → 刷新 → 确认成交，最终 COMPLETED / SOLD；卖家发笔记本 → 买家 A 下单取消 → 买家 B 重新下单并确认，原订单 CANCELLED、新订单 COMPLETED、商品 SOLD，商品 ID 不变、两个订单 ID 不同。卖家能看到取消历史和新订单，三个登录态互不覆盖。390px 宽度的订单、搜索与发布页面均无横向溢出。

最终测试日志：`.local/tmp/stage3-db-tests.log`、`.local/tmp/stage3-http.log`、`.local/tmp/stage3-browser.log`、`.local/tmp/stage3-demo-cli.log`、`.local/tmp/stage12-browser-regression.log`、`.local/tmp/stage3-invariants.log`。Maven 原始报告位于各模块的 `target/surefire-reports` 与 `target/failsafe-reports`。

脱敏业务证据：`docs/evidence/local/smoke-stage3.json`、`browser-stage3.json`，以及 `stage3-demo-check_38937cb0-*.json`（本窗逐条命令验收）。它们只保存测试项目、ID、状态、价格和账号名，不含密码或 JWT。脚本使用的临时登录凭据仅在忽略的 `.local/run` 中；该目录的文件不要截图或交付。

截图、录屏与断网操作未自动执行。人工步骤及可直接运行的 PowerShell 命令见 [阶段 3 实测手册](manual-stage3.md)。服务已用最终构建启动并保留供本机演示，统一入口为 `http://127.0.0.1:8080`。

## 过程中发现并修复的问题

| 真实失败摘要 | 处理与最终验证 |
| --- | --- |
| 受限环境 Maven 下载报 `不知道这样的主机 (repo.maven.apache.org)`；Vite 报 `EPERM: operation not permitted, realpath .../web/src/main.js` | 使用本机正常工具权限下载到项目内缓存并构建；没有修改全局 Docker 或系统配置；最终构建成功 |
| 首轮 Java 编译报 `对 query 的引用不明确`，ResultSet 方法引用匹配到 JdbcTemplate 重载 | RowMapper 方法改名为 mapListing / mapOrder；完整构建与测试通过 |
| 浏览器第一次全品类搜索未显示刚发布的商品，等待详情按钮超时；相同接口返回空数组 | 确认为本机 openGauss 空字符串作 NULL 处理，原 `?=''` 可选条件不成立；改为仅在非空品类时附加参数化过滤，增加全品类真实数据库正例，后端与浏览器回归通过 |
| 演示脚本 Verify 条件的换行报 `Missing closing ')' after expression in 'if' statement` | 将逻辑连接符放在上一行末尾，重新解析全部脚本并执行全部 12 次演示命令通过 |
| 补充只读检查时，gsql 的无密码 SET ROLE 报 `set role denied`，使用环境变量的登录尝试报 `login denied` | 未修改账号或权限；改用与已通过的集成测试相同的正常 JDBC 登录，trade_app 三项全库一致性检查均为 0 |

当前目录实际为尚无 commit 的 Git 仓库，源码处于未跟踪状态，与本次请求中“最近一次 commit”描述不同；没有创建、覆盖、提交或推送 Git 历史。真实 `.env`、`.local/`、stage/dist/verify、证据原件与根目录 PDF 仍被排除。

公共认证实现参考 [Spring Security 6.5 JWT 官方文档](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/resource-server/jwt.html)。
