# 第一版运行与交付

2026-11-24 最新结构：原前端迁为 `frontend-user`，管理功能独立保留于 `frontend-admin`。首页展示帖子，找房位于 `/find`，统一六项用户菜单和两个工作台。当前规范见 [用户端与管理端工程边界](frontend-user.md)，下方早期记录仅作历史。
这是可本地演示的模拟业务第一版。功能、证据和限制见booking.md、acceptance.md、completion-plan.md。未部署公网，不把示例视为部署成功。

## 环境和SQL

已用版本：JDK21、Maven3.9.9、Node22.18、MySQL8.4、Redis7.4、RocketMQ5.3.4。依赖见backend/pom.xml和frontend-user/package-lock.json。开发中间件的端口绑定在虚拟机私网地址 `192.168.100.90`，请将这些端口的访问范围限于开发机。排查连接问题时保留现有数据卷。

虚拟机已有项目目录、使用旧配置时，在 Windows 项目根目录的 PowerShell 同步端口映射和 Broker 配置。

```powershell
scp .\infra\compose.yml root@192.168.100.90:/root/enjoy-rent/infra/compose.yml
scp .\infra\rocketmq\broker.conf root@192.168.100.90:/root/enjoy-rent/infra/rocketmq/broker.conf
```

在运行 Docker 的 Linux 虚拟机上进入项目目录，启动中间件并查看端口映射。

```bash
cd /root/enjoy-rent
docker compose --env-file .env -f infra/compose.yml up -d mysql redis namesrv broker
docker compose --env-file .env -f infra/compose.yml ps
```

.env包含MYSQL_DATABASE、MYSQL_USER、MYSQL_PASSWORD、MYSQL_ROOT_PASSWORD且被Git忽略。Compose读取.env不等于Java自动得到变量。应用用业务账号，管理凭据只用于显式安装结构及独立测试库DDL，不将root作为运行账号。

虚拟机使用新数据卷且需要原开发数据时，先恢复原库备份。已有表的数据库先核查结构，只执行缺少的增量。全新空库按以下顺序执行 SQL。

1. infra/sql/create_user_tables.sql
2. infra/sql/create_file_object_table.sql
3. infra/sql/create_owner_catalog_tables.sql
4. infra/sql/create_wallet_tables.sql
5. infra/sql/create_promotion_tables.sql
6. infra/sql/create_booking_tables.sql
7. infra/sql/extend_wallet_for_rewards.sql
8. infra/sql/create_support_tables.sql
9. infra/sql/create_property_post_tables.sql
10. infra/sql/create_social_notification_tables.sql

首页房源帖子的点赞、收藏和公开评论依赖第9项增量；本机已于2026-11-23显式安装并核验。其他环境需检查后再执行，详情见 [房源帖子浮窗与互动](property-posts.md)。

2026-11-24 的通知与关注、评论回复还依赖第10项增量；本机已安装并核验三表，未改写既有记录，未启动 HTTP 后端。其他环境升级服务前需执行，详见 [通知界面与用户关注](social-notifications.md)。

时间UTC，金额整数分。DDL不能依靠业务事务整体回滚；先备份结构和数据，执行后核查外键、CHECK、唯一键及只追加触发器。本机本轮安装是否获准与完成以acceptance.md为准。没有应用自动迁移或Flyway。运行账号仅授予必要业务表读写，结构管理权限交给迁移管理员。

2026-11-25 的社区评论、回复及评论点赞还依赖 `create_post_comment_tables.sql`，通过 `infra/scripts/InstallPostCommentSchema.java` 显式安装和检查。仅新增三表，保留原房源评论及ID；当前本机三表均已安装并复核。公开主页不需要改写用户资料，未上传头像时显示默认头像。接口与安装命令见 [帖子评论、回复与公开主页](post-comments.md)。

帖子分享与社区帖子点赞还依赖 `create_post_share_tables.sql`；升级应用前使用 `infra/scripts/InstallPostShareSchema.java` 显式检查和安装。本机四表已核验，既有消息未改写；新版本消息历史读取需要该增量。完整接口及安装步骤见[帖子详情与私信分享](post-sharing.md)。

2026-11-26 的主页直接私信要求会话类型包含 `USER`。全新库初始化SQL已更新；旧库使用 `infra/scripts/EnableUserConversations.java check/install` 显式识别并替换会话类型CHECK。本机已升级及复核，保留原会话、消息和参与人保护，不新增表。完整说明见[通用个人主页](user-home.md)。

## Windows 后端直连虚拟机里的 Docker 服务

虚拟机地址配置在 `backend/src/main/resources/application.yml` 的 `app.infra.host`。Spring Boot 默认连接以下端点。

| 服务 | Windows 后端使用的地址 |
| --- | --- |
| MySQL | `192.168.100.90:13306` |
| Redis | `192.168.100.90:16379` |
| RocketMQ NameServer | `192.168.100.90:9876` |
| RocketMQ Broker | 由 NameServer 返回 `192.168.100.90:10911`，Compose 也发布 `10909` |

当前共享开发环境由 Windows IDEA 的 `EnjoyRentApplication` 读取仓库根目录 `.env`。它启用 `SPRING_PROFILES_ACTIVE=sentinel-sim`、`PROPERTY_EVENTS_ENABLED=true` 和 `PHASE3_ENABLED=true`。此配置通过虚拟机的 `27379`、`27380`、`27381` 三个 Sentinel 发现 Redis 主节点。保留现有 `CACHE_MASTER_PERMIT_FILE` 路径和 `PROPERTY_BLOOM_MODE=SHADOW`。日常重启用同一 IDEA 配置，启动后核对健康端点、首页数量和 MQ 消费组。[三期开发环境验收与复查命令](phase3-verification.md#共享开发环境上线)

更换虚拟机 IP 时，后端改 `app.infra.host` 一处。虚拟机的 `infra/compose.yml` 端口绑定、Dashboard 的监听地址和 NameServer 地址，以及 `infra/rocketmq/broker.conf` 的 `brokerIP1` 也应使用新地址。

在 Windows 的 IDEA 或 PowerShell 中给后端进程设置虚拟机数据库的 `MYSQL_DATABASE`、`MYSQL_USER` 和 `MYSQL_PASSWORD`，然后启动后端。若以前设置过 `SPRING_DATASOURCE_URL`、`SPRING_DATA_REDIS_HOST` 或 `ROCKETMQ_NAMESRV`，清除旧值即可使用 YAML 中的地址。两个 Vite 服务都将 `/api` 和 `/ws` 代理到 Windows 上的 `127.0.0.1:8088`。后端启动后，在 Windows 检查 MySQL 和 Redis，预期 `components.db.status` 与 `components.redis.status` 均为 `UP`。

```powershell
Invoke-RestMethod 'http://127.0.0.1:8088/actuator/health/infra' | ConvertTo-Json -Depth 4
```

开发预约异步消息时，为 Java 进程设置 `BOOKING_MQ_ENABLED=true`，并按下文的预约消息步骤核对两个 Topic。在虚拟机项目目录查询 Broker 注册信息，核对 `enjoy-rent-broker` 公布的地址为 `192.168.100.90:10911`。

```bash
docker compose --env-file .env -f infra/compose.yml exec -T broker sh mqadmin clusterList -n namesrv:9876
```

如果 Compose 已发布新端口，但 `clusterList` 仍显示旧 IP，可在虚拟机执行 `docker compose --env-file .env -f infra/compose.yml up -d --no-deps --force-recreate broker`，让 Broker 重新载入挂载的配置，然后复查注册地址。

独立 SQL 安装工具及部分集成测试使用各自的回环地址。需要从 Windows 运行这些工具时，可按需用 SSH 将其本地端口转发到虚拟机同名端口，例如 MySQL 使用 `-L 127.0.0.1:13306:192.168.100.90:13306`。`infra/scripts/Test-BookingMqPhase1.ps1` 还会调用 Docker CLI，在该 PowerShell 里选择指向虚拟机的 Docker context。

## 在 Windows 打开虚拟机上的 RocketMQ Dashboard

在虚拟机上应用更新后的 Compose 配置，启动 Dashboard。

```bash
cd /root/enjoy-rent
docker compose --env-file .env -f infra/compose.yml up -d dashboard
```

Dashboard 使用 Linux 宿主网络，在 `192.168.100.90:8082` 提供管理页面。本环境的 Windows 开发机地址是 `192.168.100.1`，虚拟机网卡 `ens33` 属于 firewalld 的 `public` 区域。以下规则允许这台开发机访问管理端口，并在虚拟机重启后保留。开发机地址或区域有变化时，请相应调整。[firewalld 规则说明](https://firewalld.org/documentation/man-pages/firewall-cmd.html)

```bash
rule='rule family="ipv4" source address="192.168.100.1/32" destination address="192.168.100.90/32" port port="8082" protocol="tcp" accept'
firewall-cmd --zone=public --add-rich-rule="$rule" &&
firewall-cmd --permanent --zone=public --add-rich-rule="$rule"
```

在 Windows 浏览器打开 [RocketMQ Dashboard](http://192.168.100.90:8082/)。在「集群」页确认 `EnjoyRentCluster` 下出现 `enjoy-rent-broker`，点击 Broker 的状态查看运行数据。「主题」和「消费者」页分别展示 Topic 与消费进度。[Dashboard 官方使用指南](https://github.com/apache/rocketmq-dashboard/blob/rocketmq-dashboard-2.1.0/docs/1_0_0/UserGuide_CN.md)

## 预约款资金流向迁移

新版`create_booking_tables.sql`适用于空库；已有`deposit_entry(account_code,delta_fen)`的库使用`infra/sql/migrate_deposit_entry_to_transfers.sql`。只编写和验证迁移脚本不表示已升级业务库；旧结构不能直接运行新版预约款写入代码。

1. 使用管理账号备份结构、数据和触发器，停止所有应用实例、任务和其他预约款写入者，保持停写直到迁移核验及新版部署完成。
2. 使用MySQL客户端批处理或遇错立即中止的SQL执行器，选定目标数据库；在同一连接先执行`SET @deposit_entry_migration_writes_paused = 1;`，再执行完整迁移文件。该变量只是显式操作确认，不能代替实际停止写入。禁止`--force`、忽略SQL异常或单独跳过失败语句。
3. 脚本先核验每笔交易恰有一条-5000和一条+5000的正确科目记录，异常则在修改账本表前拒绝。验证通过后更新父表枚举、填充中间表并核对覆盖和金额，再为新表建立只追加触发器并原子切换名称。
4. 完成后应有`transfer_count = transaction_count`，`legacy_entry_count = 2 * transfer_count`；父子kind为ENUM，transaction_id唯一，两个账本表和归档表均有禁止改删触发器。新记录沿用旧负向分录ID；原流水及归档分录保持原样。
5. 部署匹配新结构的应用后恢复写入。不要给运行账号授予`deposit_entry_legacy`写入权限，也不要删除归档表。

迁移中的DDL会隐式提交，不能依靠事务回滚。发生错误时保持停写，保留中间表和错误现场，依据备份恢复或由管理者核查后继续；不要直接重跑或自动删除归档、中间表。脚本拒绝已有归档／中间表和已升级结构。停写后若需要回退，应以完整迁移前备份恢复匹配旧应用的结构；恢复写入后不能仅重命名旧表回退，否则会遗漏新记录。

迁移回归命令：使用JDK21执行`mvn -f backend/pom.xml "-Dtest=WorkflowPersistenceIT,DepositEntryMigrationIT" test`。这些测试仅使用随机独立数据库，不启动真实HTTP服务器。

## 密钥和管理员

开发密钥在.local/keys，生产设置外部JWT_KEY_DIRECTORY和OWNER_IDENTITY_KEY_FILE。身份HMAC密钥必须稳定、独立备份，不能随意重新生成，否则会破坏产权人去重。JWT重叠换钥和全部设备退出尚未实现，换钥需明确会话退出策略。

管理员不由注册授予。注册指定虚构演示账号后，经核对使用infra/sql/grant_admin_role.sql.example单独授权；不要给所有用户管理员。测试权限夹具只存在随机独立库。

## 启动

先为Java进程设置MYSQL_DATABASE、MYSQL_USER、MYSQL_PASSWORD。生产还需JWT_ISSUER、JWT_AUDIENCE、JWT_KEY_ID、JWT_KEY_DIRECTORY、OWNER_IDENTITY_KEY_FILE、FILE_STORAGE_ROOT。

```powershell
mvn -f backend/pom.xml -DskipTests package
java -jar backend/target/enjoy-rent-backend-1.0-SNAPSHOT.jar --spring.profiles.active=demo
```

后端默认监听 `127.0.0.1:8088`。助手可以为测试临时启动实例，结束后关闭本次实例，检查端口释放并清理本次的测试数据及资源。demo 仅用于虚构演示，开放固定套餐充值和原租客 50 元模拟付款。该功能默认关闭，prod 即使同时启用 demo 也会关闭。

### 预约接受通知和付款到期消息（一期）

已执行的故障场景和验证边界见[一期验收记录](rocketmq-phase1-verification.md)。

预约、通知和资金仍在同一个应用及同一个 MySQL 数据源内。新库使用现行建表脚本。已有旧库在部署新版应用前执行一次 [预约发件箱增量](../infra/sql/migrate_booking_accept_notice.sql)。旧行的通知标记保持 `NULL`，原付款超时标记继续有效。

开发 Broker 开启自动建主题。首次部署先建付款到期检查的 DELAY Topic，让预约客户端能在启动时查到业务主题路由。房东接受预约后，首次发送普通通知时可自动创建 NORMAL Topic，也可以提前创建。已有 Topic 按下表核对类型。开发环境用 `BOOKING_MQ_ENABLED=true` 启动预约客户端，生产配置默认开启。NameServer 默认使用 `app.infra.host` 的 `9876` 端口，也可通过 `ROCKETMQ_NAMESRV` 单独指定。

| 任务 | 默认 Topic 与类型 | Tag | 默认消费组 |
| --- | --- | --- | --- |
| 租客接受通知 | `enjoy-rent-booking-events`，NORMAL | `BOOKING_ACCEPTED` | `enjoy-rent-business-notice-v1` |
| 付款到期检查 | `enjoy-rent-booking-payment-timeout`，DELAY | `BOOKING_V1` | `enjoy-rent-booking-v1-consumer` |

```powershell
docker compose --env-file .env -f infra/compose.yml exec broker sh mqadmin updateTopic -n namesrv:9876 -b 127.0.0.1:10911 -t enjoy-rent-booking-payment-timeout -a +message.type=DELAY
# 可选：预建普通通知 Topic
docker compose --env-file .env -f infra/compose.yml exec broker sh mqadmin updateTopic -n namesrv:9876 -b 127.0.0.1:10911 -t enjoy-rent-booking-events -a +message.type=NORMAL
```

可覆盖 `BOOKING_MQ_TOPIC`、`BOOKING_MQ_GROUP`（付款组名前缀）、`BOOKING_NOTICE_TOPIC` 和 `BOOKING_NOTICE_GROUP`。分步上线时，先打开 MQ 并设 `BOOKING_ASYNC_ACCEPT_NOTICE=false` 部署消费者，核对订阅后设为 `true` 并重启切换新接受动作。显式关闭 MQ 的开发环境沿用同步通知。回退通知写入时保持 MQ 开启，以排空已提交的待办。 需要单独暂停站内信消费组时，在其所有实例设 `BOOKING_NOTICE_CONSUMER_ENABLED=false` 并重启；发送和付款到期检查仍运行。恢复该开关并以原消费组名启动即可读取积压。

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

前端另开终端：

```powershell
cd frontend-user
npm ci
npm run dev
```

访问http://127.0.0.1:5173，/api代理8088。前端不启动后端。登录后申请房东/创作者，从导航进入审核、房源、钱包、社区、预约成交和消息服务。0.6%逐笔费用在奖励结算发生。

生产npm run build，将frontend-user/dist交给Nginx，同源代理示例infra/nginx/enjoy-rent.conf.example，进程示例infra/systemd/enjoy-rent.service.example。实际部署配置域名及HTTPS；私有文件不映射公开目录，Token不放URL。Vite和preview不当作生产入口。

文字咨询使用同站点`/ws/conversations`，代理须支持WebSocket升级。现有Vite和Nginx示例已配置。生产同源部署使用默认来源检查，显式跨域时通过`WS_ALLOWED_ORIGINS`填写明确来源。当前实时连接管理按单实例运行，扩容需增加跨实例广播。详细协议见[咨询WebSocket](conversations-websocket.md)。

## 验证和演示

### 房源缓存上线

1. 在目标业务库先执行 [核对标记行迁移](../infra/sql/migrate_property_id_gate.sql) 和 [统计版本迁移](../infra/sql/create_property_stats_version.sql)。两份脚本可重复执行。新库使用 [完整建库脚本](../infra/sql/enjoy_rent_schema.sql) 已含两项。历史互动保留原计数，缺失版本行按 0 读取。
2. 按环境与业务库配置 `BUSINESS_CACHE_REDIS_PREFIX`。共享同一业务库的节点使用同一前缀，每个独立库使用自己的前缀。部署所有房源及互动写节点，在混合部署窗口安排原写者退出；启用新读节点前确保所有互动写者均递增统计版本。默认 `BUSINESS_CACHE_MODE=TWO_LEVEL`。需要旁路读时可选 `DIRECT`，仅 Redis 对照使用 `REDIS`。
3. `PROPERTY_BLOOM_ENABLED` 初始为 `false`。房源自增写入口全部升级、旧事务结束后设为 `true`。后台首次核对完整范围前，读接口按主库结果响应。批量导入协议、重建步骤和可调参数见[房源过滤器手册](property-id-bloom.md)。

两级缓存的故障窗口、统计口径和复测命令见[一期验收记录](phase1-cache-verification.md)。

```powershell
powershell -File infra/scripts/Verify.ps1
```

默认只选择单元/MockMvc，加-IncludeDatabase执行明确列出的数据库测试；不启动真实后端。文件、房源、资金和工作流测试均建立enjoy_rent_wallet_test_{随机值}独立库并结束销毁，管理凭据只在测试进程内读取；不能指向生产或用业务库代替隔离测试库。不要无筛选运行LiveIT。

前端npm run test、npm run build、npm run test:e2e。浏览器用例模拟API，仅临时启动preview并自动关闭，不等于浏览器连接真实生产后端。

一期数据库故障用例为 `BookingDeliveryPersistenceIT`。从仓库根目录执行 `./infra/scripts/Test-BookingMqPhase1.ps1` 可运行非 Web 的真实 MySQL 与 Broker 验收，覆盖真实延时消息、锁超时及独立 JVM 在 SEND_OK 后退出。脚本需 JDK 21、Maven 及上述已启动的容器，每轮创建随机 NORMAL 和 DELAY 主题，用完后清理主题、消费组和偏移量。加 `-WithHttp` 会运行 `WorkflowLiveIT`，使用单个随机本机端口和新建的隔离资源，结束后关闭测试后端。缩短付款窗口的触发器只建在随机测试库中，截止时间在接受事务内确定。

演示顺序：房东审核→整租/分间审核上架→模拟充值→推广报价/接受→帖子卡→租客访问预约→接受/50元→核验到场→不租全退；再演示成交意向、双方凭证、管理员批准。补看未退款抵租、30天去重、48小时异议和MQ关单。实际演示不通过客户端改金额、归属或截止时间；自动验收为缩短等待只修改隔离测试库时间夹具。

## 运行边界

付款15分钟、意向24小时、退款7天、奖励48小时有数据库补查；发件箱失败保留重试。日志核对BOOKING_TIMEOUT_SENT/RECEIVED和MQ_TIMEOUT_CHECK，管理员检查账本。资金差异通过调查和新增业务更正，不能UPDATE/DELETE原流水。正常终止后端，等待Tomcat、连接池和MQ客户端关闭。

没有真实支付/提现、官方实名产权核验、电子签约、实时聊天、地图推荐或自动债务追偿。文件巡检、配额、病毒扫描、大规模离线对账及统一告警属于后续运营建设；本地模拟第一版不声称完成公网部署、压力测试或生产灾难恢复。


## 创作者角色命名迁移

2026-11-25起角色使用 `CREATOR`／创作者。旧库升级前先停止旧后端，再显式执行 `MigrateCreatorRole`；新后端使用新的档案表和参与者字段。完整步骤及历史快照兼容见[创作者角色统一命名](creator-role.md)。本机已在用户确认停服后完成迁移并复核，其他环境须独立执行。
