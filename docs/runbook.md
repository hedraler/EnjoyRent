# 第一版运行与交付

2026-11-24 最新结构：原前端迁为 `frontend-user`，管理功能独立保留于 `frontend-admin`。首页展示帖子，找房位于 `/find`，统一六项用户菜单和两个工作台。当前规范见 [用户端与管理端工程边界](frontend-user.md)，下方早期记录仅作历史。
这是可本地演示的模拟业务第一版。功能、证据和限制见booking.md、acceptance.md、completion-plan.md。未部署公网，不把示例视为部署成功。

## 环境和SQL

已用版本：JDK21、Maven3.9.9、Node22.18、MySQL8.4、Redis7.4、RocketMQ5.3.4。依赖见backend/pom.xml和frontend-user/package-lock.json。容器只绑定回环端口，排错不能随意删除持久卷。

根目录启动中间件：

```powershell
docker compose --env-file .env -f infra/compose.yml up -d mysql redis namesrv broker
```

.env包含MYSQL_DATABASE、MYSQL_USER、MYSQL_PASSWORD、MYSQL_ROOT_PASSWORD且被Git忽略。Compose读取.env不等于Java自动得到变量。应用用业务账号，管理凭据只用于显式安装结构及独立测试库DDL，不将root作为运行账号。

全新空库依序显式执行以下SQL；既有库先核查，只执行缺少增量，不覆盖已有表：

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

java命令会启动后端，助手执行前必须另获用户明确批准。后端默认127.0.0.1:8088。demo仅用于虚构演示，开放固定套餐充值和原租客50元模拟付款；默认关闭，prod即使同时有demo也关闭。

真实预约MQ业务需先创建DELAY主题，设置BOOKING_MQ_ENABLED=true。可配置ROCKETMQ_NAMESRV、BOOKING_MQ_TOPIC、BOOKING_MQ_GROUP隔离部署；默认127.0.0.1:9876、enjoy-rent-booking-payment-timeout、enjoy-rent-booking-v1。已有主题核对message.type，不依赖自动创建：

```powershell
docker compose --env-file .env -f infra/compose.yml exec broker sh mqadmin updateTopic -n namesrv:9876 -b 127.0.0.1:10911 -t enjoy-rent-booking-payment-timeout -a +message.type=DELAY
```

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

```powershell
powershell -File infra/scripts/Verify.ps1
```

默认只选择单元/MockMvc，加-IncludeDatabase执行明确列出的数据库测试；不启动真实后端。文件、房源、资金和工作流测试均建立enjoy_rent_wallet_test_{随机值}独立库并结束销毁，管理凭据只在测试进程内读取；不能指向生产或用业务库代替隔离测试库。不要无筛选运行LiveIT。

前端npm run test、npm run build、npm run test:e2e。浏览器用例模拟API，仅临时启动preview并自动关闭，不等于浏览器连接真实生产后端。

WorkflowLiveIT必须另获批准，先创建enjoy-rent-accept-{16位随机hex}独立DELAY主题，以WORKFLOW_TEST_TOPIC传入。测试关闭补查，证明Broker延时关单；独立库、认证命名空间和文件自动清理，结束还需删除测试主题并确认后端端口/进程关闭。旧模块许可不代表新启动授权。

演示顺序：房东审核→整租/分间审核上架→模拟充值→推广报价/接受→帖子卡→租客访问预约→接受/50元→核验到场→不租全退；再演示成交意向、双方凭证、管理员批准。补看未退款抵租、30天去重、48小时异议和MQ关单。实际演示不通过客户端改金额、归属或截止时间；自动验收为缩短等待只修改隔离测试库时间夹具。

## 运行边界

付款15分钟、意向24小时、退款7天、奖励48小时有数据库补查；发件箱失败保留重试。日志核对BOOKING_TIMEOUT_SENT/RECEIVED和MQ_TIMEOUT_CHECK，管理员检查账本。资金差异通过调查和新增业务更正，不能UPDATE/DELETE原流水。正常终止后端，等待Tomcat、连接池和MQ客户端关闭。

没有真实支付/提现、官方实名产权核验、电子签约、实时聊天、地图推荐或自动债务追偿。文件巡检、配额、病毒扫描、大规模离线对账及统一告警属于后续运营建设；本地模拟第一版不声称完成公网部署、压力测试或生产灾难恢复。


## 创作者角色命名迁移

2026-11-25起角色使用 `CREATOR`／创作者。旧库升级前先停止旧后端，再显式执行 `MigrateCreatorRole`；新后端使用新的档案表和参与者字段。完整步骤及历史快照兼容见[创作者角色统一命名](creator-role.md)。本机已在用户确认停服后完成迁移并复核，其他环境须独立执行。
