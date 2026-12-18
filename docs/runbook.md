# 享租客运行手册

Windows 本机运行 Java 21 后端和两个 Vue 应用，Docker Desktop 的 WSL2 Linux 引擎运行中间件。以下 PowerShell 命令在仓库根目录执行。本文保留旧版本迁移说明，当前验收结果见[完整测试验收报告](完整测试验收报告.md)。

## 启动

首次安装和日常运行使用同一入口。准备 Docker Desktop、JDK 21、Maven、Node.js、npm 和 Python 3.11，详细前提见 [Windows 本地开发环境部署指南](Windows本地开发环境部署指南.md)。

```powershell
.\infra\scripts\Start-Dev.ps1
.\infra\scripts\Check-Infra.ps1 -IncludeApplications
```

启动脚本按顺序准备本机配置和中间件、检查并初始化数据库、启动后端、生成演示数据、启动双端 Vite，最后核验健康状态。`-WithTestBackend` 额外准备隔离测试库和 `18088` 测试服务。更改 Java 代码或应用配置后可用 `-Restart` 重新构建并替换受管进程。只需停止应用时保留中间件。

```powershell
.\infra\scripts\Stop-Dev.ps1 -KeepInfra
```

全部停用时执行 `.\infra\scripts\Stop-Dev.ps1`，脚本保留项目容器和数据卷。仅关测试后端用 `-OnlyTest`。

| 服务 | 默认本机入口 | 检查方法 |
| --- | --- | --- |
| 用户端、管理端 | [用户端](http://127.0.0.1:5173/) · [管理端](http://127.0.0.1:5174/) | 检查页面与各自的 `/api/health` 代理 |
| Spring Boot | [基础设施健康](http://127.0.0.1:8088/actuator/health/infra) | 总状态以及 `components` 下的 `db`、`redis`、`cachePermit` 状态均为 `UP` |
| MySQL 8.4 | `127.0.0.1:13306` | `.\infra\scripts\Check-Database.ps1` 核查结构、约束及事务 |
| Redis 7.4 | `127.0.0.1` 的 `17379–17381` 和 `27379–27381` | 三个 Sentinel 发现当前主节点，核验两个副本与[主节点许可](cache-sentinel-sim.md) |
| 独立测试 Redis | `127.0.0.1:16379` | 普通 Java 测试用单独的 Redis，与开发会话隔离 |
| RocketMQ 5.3.4 | `127.0.0.1:9876`、`10911`、`10909` | 在 [Dashboard](http://127.0.0.1:8082/) 核实 `EnjoyRentCluster` 下的 `enjoy-rent-broker` 注册为 `127.0.0.1:10911` |

脚本固定使用 `desktop-linux` 本机引擎，以 `enjoy-rent-dev` 项目合并两个 Compose 文件。开发端口只发布在回环地址。Dashboard 与 Broker 共用容器网络命名空间，两者都能访问 NameServer 返回的 Broker 地址。排查端口、持久化或启动异常时，按 [Docker 中间件部署与维护](Docker中间件部署与维护.md) 核查现有项目，保留原卷和凭据。

## 环境与 SQL

- 从 [.env.example](../.env.example) 核对变量。`Start-Infra.ps1` 会在全新环境中生成缺少的开发口令。已有项目卷但缺少口令时，先恢复配套的 `.env`。本地配置、密钥和备份不要提交或贴进日志。
- `Start-Backend.ps1` 将应用配置传给 Java 子进程，使用 `demo` 和业务账号。开发端及浏览器测试端都走 Sentinel。普通 Java 测试由 [application.properties](../backend/src/test/resources/application.properties) 选择独立 Redis，哨兵专项另建临时集群。生产配置单独提供。
- 仅准备中间件和数据时依次运行 `.\infra\scripts\Start-Infra.ps1`、`.\infra\scripts\Init-Database.ps1` 和 `.\infra\scripts\Check-Database.ps1`。按[数据库初始化与恢复指南](数据库初始化与恢复指南.md)核对当前结构、历史备份和已支持的增量。建库计划包含基础 SQL 之后的增量，不能只导入旧快照或按文件名重放全部迁移。
- 业务时间采用 UTC，金额存为整数分。DDL 会隐式提交。已有库升级前先备份并停写，升级后核对外键、CHECK、唯一键和只追加触发器。应用使用业务账号，结构管理和随机测试库各有独立授权范围。

### 历史增量索引

2026-11-23 至 11-26 的分步安装涉及[房源帖子互动](property-posts.md)、[通知和关注](social-notifications.md)、[帖子评论与回复](../infra/sql/create_post_comment_tables.sql)、[私信分享](conversations-websocket.md#帖子分享消息2026-11-25)及[通用个人主页](frontend-user.md#页面职责与权限)。这批 SQL 用于核对旧版本。当前空库和受支持的旧库统一使用上面的初始化与检查脚本。

旧手稿 `post-comments.md`、`post-sharing.md`、`user-home.md` 仅存于本机。新目录可查[接口清单](apifox/导入说明.md#接口清单)、[功能与表结构对照](全项目完善任务清单.md#按功能查页面接口和持久化记录)和[真实社区验收](用户端页面验收.md#真实社区和-websocket)。

## 预约款资金流向迁移

本节仅适用于仍有 `deposit_entry(account_code,delta_fen)` 的历史数据库。对应版本的 `create_booking_tables.sql` 面向当时的空库，现有旧分录需先评估 `infra/sql/migrate_deposit_entry_to_transfers.sql` 的适用性。旧结构不能直接运行新预约款写入代码。当前本机建库使用 `Init-Database.ps1`，无需另跑此迁移。

1. 使用管理账号备份结构、数据和触发器，停止所有应用实例、任务和其他预约款写入者，保持停写直到迁移核验及新版部署完成。
2. 使用MySQL客户端批处理或遇错立即中止的SQL执行器，选定目标数据库；在同一连接先执行`SET @deposit_entry_migration_writes_paused = 1;`，再执行完整迁移文件。该变量只是显式操作确认，不能代替实际停止写入。禁止`--force`、忽略SQL异常或单独跳过失败语句。
3. 脚本先核验每笔交易恰有一条-5000和一条+5000的正确科目记录，异常则在修改账本表前拒绝。验证通过后更新父表枚举、填充中间表并核对覆盖和金额，再为新表建立只追加触发器并原子切换名称。
4. 完成后应有`transfer_count = transaction_count`，`legacy_entry_count = 2 * transfer_count`；父子kind为ENUM，transaction_id唯一，两个账本表和归档表均有禁止改删触发器。新记录沿用旧负向分录ID；原流水及归档分录保持原样。
5. 部署匹配新结构的应用后恢复写入。不要给运行账号授予`deposit_entry_legacy`写入权限，也不要删除归档表。

迁移中的DDL会隐式提交，不能依靠事务回滚。发生错误时保持停写，保留中间表和错误现场，依据备份恢复或由管理者核查后继续；不要直接重跑或自动删除归档、中间表。脚本拒绝已有归档／中间表和已升级结构。停写后若需要回退，应以完整迁移前备份恢复匹配旧应用的结构；恢复写入后不能仅重命名旧表回退，否则会遗漏新记录。

迁移回归可用 JDK 21 执行 `mvn.cmd -f backend/pom.xml "-Dtest=WorkflowPersistenceIT,DepositEntryMigrationIT" test`。这些测试仅使用随机独立数据库，不启动真实 HTTP 服务器。

## 密钥和管理员

开发密钥保存在 `.local/keys`。妥善保存整对 JWT 密钥及稳定的产权人身份 HMAC 密钥，后者变化会破坏产权人去重。JWT 重叠换钥及全部设备退出仍需单独规划。

管理员权限不随注册授予。本地初始化准备独立的虚构演示管理员，使用方法见[项目演示操作指南](项目演示操作指南.md)。已有环境授权时先核对目标账号，仅对指定账号执行 `infra/sql/grant_admin_role.sql.example` 对应操作。`demo` 允许固定套餐模拟充值和原租客 50 元模拟付款，生产禁用演示功能。

## 生产配置

生产独立激活 `prod` 配置，按 [application-prod.yml](../backend/src/main/resources/application-prod.yml) 注入数据库、MQ、Redis、JWT 和文件配置。必须显式指定 `REDIS_SENTINEL_NODES`、`CACHE_MASTER_PERMIT_FILE`、`JWT_ISSUER`、`JWT_AUDIENCE`、`JWT_KEY_ID`、`JWT_KEY_DIRECTORY`、`OWNER_IDENTITY_KEY_FILE` 和 `FILE_STORAGE_ROOT`。同机部署与外部哨兵见[生产部署](cache-sentinel-sim.md#生产部署)。生产使用独立凭据、命名空间及许可，勿复用开发配置。

两个前端分别执行 `npm run build`，将各自的 `dist` 部署到对应站点。参见 [Nginx 示例](../infra/nginx/enjoy-rent.conf.example)、[systemd 示例](../infra/systemd/enjoy-rent.service.example)及[用户端与管理端工程边界](frontend-user.md)。配置域名、HTTPS 和同源 `/api` 代理。私有文件不映射到公开目录，Token 不放进 URL。

用户端咨询经 `/ws/conversations`，代理需支持 WebSocket 升级。默认检查同源，确需跨域时用 `WS_ALLOWED_ORIGINS` 指明允许的来源。开启四期后按[四期验收记录](phase4-verification.md)核对跨节点会话推送、工作台投影与消费组。协议见[咨询 WebSocket](conversations-websocket.md)。

### 预约接受通知和付款到期消息（一期）

Windows 联调和中间件重启的适用范围见 [RocketMQ 专项验收](RocketMQ专项验收.md)。早期故障记录见[一期验收记录](rocketmq-phase1-verification.md)。

预约、通知和资金仍在同一个应用及同一个 MySQL 数据源内。历史版本新增[预约发件箱增量](../infra/sql/migrate_booking_accept_notice.sql)时，旧行的通知标记保留 `NULL`，原付款超时标记继续有效。当前环境通过初始化脚本核验。

开发 Broker 禁止自动建主题。`Start-Infra.ps1` 调用 `Initialize-Topics.ps1`，按类型创建缺少的八个主题并检查已有主题。类型、权限或路由异常会停止，脚本不会覆盖已有主题。开发默认 `BOOKING_MQ_ENABLED=true`，NameServer 使用 `ROCKETMQ_NAMESRV`。预约相关两项如下。

| 任务 | 默认 Topic 与类型 | Tag | 默认消费组 |
| --- | --- | --- | --- |
| 租客接受通知 | `enjoy-rent-booking-events`，NORMAL | `BOOKING_ACCEPTED` | `enjoy-rent-business-notice-v1` |
| 付款到期检查 | `enjoy-rent-booking-payment-timeout`，DELAY | `BOOKING_V1` | `enjoy-rent-booking-v1-consumer` |

```powershell
.\infra\scripts\Initialize-Topics.ps1 -CheckOnly
```

可覆盖 `BOOKING_MQ_TOPIC`、`BOOKING_MQ_GROUP`（付款组名前缀）、`BOOKING_NOTICE_TOPIC` 和 `BOOKING_NOTICE_GROUP`。分步上线时，先打开 MQ 并设 `BOOKING_ASYNC_ACCEPT_NOTICE=false` 部署消费者，核对订阅后设为 `true` 并重启切换新接受动作。显式关闭 MQ 的开发环境沿用同步通知。回退通知写入时保持 MQ 开启，以排空已提交的待办。需要单独暂停站内信消费组时，在其所有实例设 `BOOKING_NOTICE_CONSUMER_ENABLED=false` 并重启；发送和付款到期检查仍运行。恢复该开关并以原消费组名启动即可读取积压。

接受事务提交后，两项任务分别入队。首次连通 Broker 时按主键分页恢复一次，两种恢复均可独立于 `app.booking.jobs-enabled` 运行。MySQL 1205 在当前 SQL 步骤以新事务最多执行四次，单次锁等待 1 秒，事务超时 3 秒，重试预算 8 秒。退避基准约为 100、200、400 毫秒并带抖动。运行中发送结果不明、回写耗尽或队列已满时，定位 `BOOKING_DELIVERY_FAILED`、`OUTBOX_SQL_STOPPED` 或 `BOOKING_RECOVERY_FAILED`，按原任务 Key 定点恢复。每次人工恢复重新获得一次有限预算。同一实例记得已收到的 Broker 确认，进程重启后依靠稳定 Key 和收件箱唯一键安全重投。

管理员使用 Bearer Token 调用 `POST /api/admin/booking-outbox/{eventId}/retry`，无请求体。接受通知使用 `BOOKING_ACCEPTED_<接受审计ID>`，付款检查使用 `BOOKING_<预约ID>`。HTTP 202 表示恢复任务已入队。下面按一笔预约核对两项标记及原租客收件记录，替换示例编号即可。

```sql
SELECT o.booking_id, o.deliver_at, o.sent AS timeout_sent, o.sent_at,
       o.accept_notice_event_id, o.accept_notice_status, n.id AS tenant_notice_id, n.read_at
FROM booking_outbox o
JOIN booking b ON b.id=o.booking_id
LEFT JOIN notification n ON n.event_id=o.accept_notice_event_id AND n.user_id=b.tenant_user_id
WHERE o.booking_id=123;
```

发送端按 Key 记录 `BOOKING_ACCEPTED_SENT` 或 `BOOKING_TIMEOUT_SENT`，消费端记录对应的 `_RECEIVED` 及投递次数。发件箱的 `SENT` 表示 Broker 确认接收，租客可见性由 `tenant_notice_id` 确认。超时消费者会留下 `MQ_TIMEOUT_CHECK` 审计。排障时同时看最早待发接受审计的时间、消费组积压、死信和超过付款期限仍待处理的预约。修复持续失败的消费后，按原消息 Key 向原消费组重放死信，保留已读时间。

## 验证和演示

在仓库根目录按需执行。下列完整组合包括隔离库、模拟接口浏览器回归及真实后端联调。

```powershell
.\infra\scripts\Start-Dev.ps1 -WithTestBackend
.\infra\scripts\Verify.ps1 -WithBrowser -WithLive
```

`Verify.ps1` 默认执行后端 `*Test` 并打包、用户端单测和双端构建。`-IncludeDatabase` 增加隔离库及脚本测试。`-WithBrowser` 运行两端模拟接口的 Playwright 测试。`-WithLive` 包含数据库检查，另跑真实 HTTP、WebSocket 与浏览器场景。逐步结果写入 `.local/windows-dev/verify-*/summary.json`，当前统计见[完整测试验收报告](完整测试验收报告.md)。

专项 Maven 命令以默认端口为准。在当前 PowerShell 会话中执行 `. .\infra\scripts\Common.ps1`，再执行 `Use-DevJava`，即可切换到 JDK 21。先执行 `Start-Dev.ps1 -WithTestBackend`，确保独立测试账号和双端依赖就绪。若修改了 `MYSQL_PORT` 或 `REDIS_TEST_PORT`，优先用自动读取本机配置的验证脚本。随机测试库使用 `enjoy_rent_wallet_test_` 前缀，禁止用开发数据或生产数据替代。

```powershell
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi -WithHttp
```

第一条通过 MySQL 和 Broker 验证消息恢复、锁超时及发送确认后独立 JVM 退出。第二条运行 `WorkflowLiveIT`，在随机端口启动临时服务，验证真实 HTTP、延时关单及重复投递。两轮分别使用随机库、主题和消费组。缩短等待的时间夹具仅用于隔离库。演示请按[项目演示操作指南](项目演示操作指南.md)切换角色，依次核验推广来源、预约、付款、到场、成交、奖励和账本，再检查取消、退款及争议分支。

### 房源缓存上线

1. 先核对[分配标记](../infra/sql/migrate_property_id_gate.sql)与[统计版本](../infra/sql/create_property_stats_version.sql)。历史互动保留原计数，缺失版本行按 0 读取。当前开发库由初始化脚本核对结构。
2. 共享同一业务库的节点使用同一 `BUSINESS_CACHE_REDIS_PREFIX`，不同库使用独立前缀。启用新读节点前确保所有互动写者都递增统计版本。默认 `BUSINESS_CACHE_MODE=TWO_LEVEL`，旁路读可选 `DIRECT`，仅 Redis 对照可选 `REDIS`。
3. 本机模板使用 `PROPERTY_BLOOM_MODE=SHADOW`。正式启用判否前，确保自增写入口均已升级、既有事务已结束、当前恢复代已完成主库核对。批量导入、重建和参数见[房源过滤器手册](property-id-bloom.md)。故障窗口和历史统计口径见[一期验收记录](phase1-cache-verification.md)。

## 运行边界

付款15分钟、意向24小时、退款7天、奖励48小时有数据库补查；发件箱失败保留重试。日志核对BOOKING_TIMEOUT_SENT/RECEIVED和MQ_TIMEOUT_CHECK，管理员检查账本。资金差异通过调查和新增业务更正，不能UPDATE/DELETE原流水。正常终止后端，等待Tomcat、连接池和MQ客户端关闭。

支持实时文字咨询。支付、退款和结算均为模拟，不提供真实支付或提现、官方实名产权核验、电子签约或自动债务追偿。文件巡检、配额、病毒扫描、大规模离线对账及统一告警属于后续运营建设；本地模拟第一版不声称完成公网部署、压力测试或生产灾难恢复。


## 创作者角色命名迁移

2026-11-25 起角色使用 `CREATOR`／创作者。当时在停服后完成迁移并复核。历史版本的迁移工具、档案表与参与者字段兼容说明见[创作者角色统一命名](creator-role.md)。现有库先对照结构和备份确认适用版本，不在新库重跑旧角色迁移。
