# 四期交付与验收

2026-12-07 在开发机启动两个独立的 Spring 应用上下文，各有 HTTP 端口、WebSocket 连接表和 Redis 订阅。两者位于同一测试 JVM，连接虚拟机 `192.168.100.90` 上的 MySQL、Redis 和 RocketMQ。先用旧模式产生历史数据，再安装迁移并启用四期。本轮未迁移共享开发库、未修改虚拟机时钟，也未启动 Windows Docker。

## 实现和实测结果

| 链路 | 实际验证 |
| --- | --- |
| 业务收件箱 | 用旧接口创建预约、接受预约、读一条信，并额外准备 502 条旧通知，其中 251 条已读。补录跨过 500 条的批次边界后，游标到达上界，所有来源记录的 ID、接收身份、已读时刻差异为零。迁移前后的租客和房东分页响应分别逐项相等。新列表直接查快照，租客查看详情时再按接收人及当前业务权限读预约或合同。 |
| 私信及角色隔离 | A 节点发文字、分享卡片和附言，B 节点用真实 WebSocket 收到各条消息。重复发送返回同一消息，重复分享返回同一批次。租客与创作者共用个人聊天，房东另有独立聊天。给房东的留言只在房东身份连接显示。租客收件箱得到房东工作台提示，推送不含会话号、联系人或正文。创作者工作区不能访问这条房东会话或标读该提示。 |
| 事务和未读 | 强制回滚发送事务后，消息、Outbox 和收件记录均为零。暂停私信通知处理，在线推送仍到达，未读会话数为 1。先标读再恢复通知处理，补写的记录保留已读状态。只标读到分享卡片时，后面的附言仍未读。读租客端提示不会清掉房东聊天角标。重投时收件记录没有增加。 |
| 恢复及撤权 | 撤销房东角色后，房东 WebSocket 关闭码为 4004，原深链返回 403。恢复资格并重连后可读离线留言。在 B 节点停用并恢复 Redis 订阅期间，A 节点照常收到新消息。B 节点收到 `SYNC_REQUIRED`，通过历史接口补到同一消息 ID。另一次测试撤销登录会话，原连接关闭码为 4003。 |
| 房东工作台 | 真实 HTTP 创建预约后待接待数为 1，接受后为 0。待收统计取已生效或自然到期合同的待付账单。通过领域服务签约、首期抵扣 5,000 分，到账后余 2 期待收、合计 200,000 分。支付下一期后余 1 期、100,000 分，与主库待付账单一致。重投较早账单事件后不变。重建前后合同摘要逐行一致。 |
| 创作者工作台 | 完成推广、预约、到场核验及奖励结算，另一实例的创作者概览显示实得 1,988 分。独立运营核实申诉后冲正，概览为零，钱包分录分别为 +1,988 和 −1,988 分。重复投递和冲正后首次处理旧结算事件均未恢复旧收益。 |
| 公开主页 | 通过真实 HTTP 分别访问有效账号、不存在的 ID 和停用账号，状态为 200、404、404。三个 Micrometer 计数器各增加 1。此样本不能代表线上空号比例，用户 ID 布隆过滤器仍未启用。 |

[双节点与迁移测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/Phase4HttpIT.java) · [账单与钱包对账](../backend/src/test/java/com/enjoyrent/infrastructure/cache/Phase4FinanceJourney.java) · [通知浏览器回归](../frontend-user/e2e/business-notices.spec.ts) · [消息浏览器回归](../frontend-user/e2e/messages.spec.ts)

## 安装和切换

1. 确认目标主库和备份，核对会话身份迁移已完成，`domain_event_outbox` 已有三期的 `delivery_channel`、`deliver_at`。在 MySQL 8 的目标库执行一次 [四期迁移](../infra/sql/migrate_phase4.sql)。脚本含 DDL，不能依靠外层事务撤回整份脚本。中途失败时先检查已创建对象，勿直接整份重跑。
2. 迁移给消息加异步通知标记，给通知加来源消息唯一约束，建立会话标读游标、业务收件箱、文案、历史补录进度、三张工作台摘要表和消费记录。通知插入和标读时由触发器同步维护收件箱，兼容仍在写原通知表的应用。新消息和历史通知沿用原 ID。
3. 在部署环境预建下表两个 NORMAL Topic。应用沿用 `ROCKETMQ_NAMESRV` 和现有 Redis 连接配置。不同应用实例使用相同的 Topic、同用途消费组和 Redis 频道。不同测试环境隔离命名。
4. 所有写入者先部署支持四期的版本。切换时暂停聊天、分享和影响摘要的交易写入，待旧事务结束后执行一次 [工作台摘要重建](../infra/sql/rebuild_phase4_workspaces.sql)，补齐安装迁移后旧模式产生的变更。该脚本从主库以串行化事务重算绝对值，大库执行前评估锁等待。
5. 所有提供服务的节点统一设置 `PHASE4_ENABLED=true`，同时切换文字和分享的通知、在线推送路径。每个启用节点的启动任务会按进度补齐历史收件箱，每批最多 500 条，批次与游标一起提交。等应用就绪、进度追平、消费组在线，再恢复流量。四期可独立于三期生产开关启用。

| 默认 Topic | Tag | 默认消费组 | 用途 |
| --- | --- | --- | --- |
| `enjoy-rent-conversation-events` | `MessageStored` | `enjoy-rent-chat-inbox-v1` | 为对方写聊天通知，房东收信时另外生成租客端提示 |
| 同上 | `ConversationCreated`、`MessageStored`、`ConversationRead`、`OwnerChatHintStored` | `enjoy-rent-chat-push-v1` | 将事件引用发往 Redis 频道 `enjoy-rent:chat:v1`，各节点重查权限和消息 |
| `enjoy-rent-workspace-events` | `BookingChanged`、`LeaseBillingChanged` | `enjoy-rent-owner-summary-v1` | 更新对应预约、合同的房东摘要 |
| 同上 | `RewardSettled`、`RewardReversed` | `enjoy-rent-creator-summary-v1` | 按已结算奖励、冲正凭证更新每笔净收益 |

Topic 可由 `CONVERSATION_EVENTS_TOPIC`、`WORKSPACE_EVENTS_TOPIC` 覆盖，Redis 频道用 `CHAT_REDIS_CHANNEL`。独立暂停消费使用 `PHASE4_CHAT_INBOX_ENABLED`、`PHASE4_CHAT_PUSH_ENABLED`、`PHASE4_OWNER_SUMMARY_ENABLED`、`PHASE4_CREATOR_SUMMARY_ENABLED`。四项默认开启，仅在四期启用时注册。暂停整个消费组需要停掉该组在所有实例上的消费者。[配置](../backend/src/main/resources/application.yml)

**核对和回退。** 以下查询可在主库检查补录和待发状态。Broker 接收只更新 Outbox 发送状态，消费进度需另查组积压、死信及目标记录。单条私信可按 `chat:message:<消息ID>` 对照源事件，按 `notification.source_message_id` 对照收件记录。工作台消费记录和摘要在同一事务提交，重投沿用原事件键。

```sql
SELECT last_id,upper_id FROM notice_backfill_progress WHERE singleton=1;
SELECT COUNT(*) AS missing_or_mismatched
FROM business_notice_backfill src LEFT JOIN business_notice_entry s ON s.notice_id=src.notice_id
WHERE s.notice_id IS NULL OR s.user_id<>src.user_id OR s.audience<>src.audience
   OR NOT (s.read_at <=> src.read_at);
SELECT delivery_channel,status,COUNT(*) AS events,MIN(occurred_at) AS oldest
FROM domain_event_outbox WHERE delivery_channel IN ('CONVERSATION','WORKSPACE')
GROUP BY delivery_channel,status;
```

回退应用时先停止相关写入，保留已启用的消费者，等四期待发事件和消费积压排空，再统一关闭 `PHASE4_ENABLED`。保留新表、触发器和游标供核对及后续重启。旧模式继续使用同节点推送和旧查询，跨实例广播、单独的房东私信提示和账单摘要暂停。重新启用前重算工作台摘要。消息正文、合同、付款和资金分录始终保存在原业务表中。

## 复现命令和边界

在项目根目录使用 PowerShell 和 JDK 21。沿用隔离测试已有的 MySQL 管理凭据，仅用于创建并清理随机测试库。两组 Topic、消费组、Redis 前缀都随机生成。专项结束时确认两个 Topic 的剩余路由及偏移均为 0，隔离库已删除。

```powershell
$env:JAVA_HOME='D:/JDK/jdk-21.0.9+10'
$env:Path="$env:JAVA_HOME/bin;$env:Path"
$vmArgs=@('-Dtest.mysql.host=192.168.100.90','-Dspring.data.redis.host=192.168.100.90',
  '-Dspring.data.redis.port=16379','-Dproperty.it.namesrv=192.168.100.90:9876',
  '-Dproperty.it.broker=192.168.100.90:10911','-DargLine=-XX:ActiveProcessorCount=4')
mvn -o -f backend/pom.xml '-Dtest=Phase4HttpIT' @vmArgs test
mvn -o -f backend/pom.xml '-Dtest=WorkflowPersistenceIT,ContractPersistenceIT,PostSharePersistenceIT,*Test' '-Dtest.mysql.session-app-time=true' @vmArgs test
npm.cmd --prefix frontend-user test
npm.cmd --prefix frontend-user run build
npm.cmd --prefix frontend-user run test:e2e -- messages.spec.ts business-notices.spec.ts post-share.spec.ts owner-workspace.spec.ts
```

- 四期专项使用真实的两套应用上下文、HTTP、WebSocket 和虚拟机中间件。双节点测试未设置数据库会话时钟，最终运行中 MySQL 比应用慢 325,183 秒。为推进资金用例，只在随机库内准备了相应的到场、奖励到期时间。
- 默认模式回归中，旧预约等用例需要数据库和应用对同一时间窗口达成一致。第二条命令仅为随机测试库的连接设置会话时间。共 227 项，226 项通过，1 项因 Windows 测试进程不能创建符号链接而跳过。时钟校准没有应用到业务配置。
- 用户端单元测试 26 项通过，生产构建通过。Edge 桌面回归 31 项通过，包括补读、保留草稿、重复推送、提示链接、分享、预约及账单。浏览器使用模拟 HTTP 和 WebSocket，与后端真实中间件专项分别执行。[1440 × 960 收件箱实装截图](phase4-inbox-desktop.png)
- 公开主页指标为 `enjoyrent.user.home.lookup`，标签 `result` 只取 `found`、`missing`、`disabled`。需要收集开发流量时，可在所需实例设置 `HOME_LOOKUP_REPORT_ENABLED=true`，默认每 5 分钟将非空窗口计数写入应用日志 `USER_HOME_LOOKUPS`，不需要开放公共监控端点。跨实例按相同观察窗口求和，用 `missing / (found + missing + disabled)` 和实际空号 SQL 量决定是否值得增加过滤器。嵌套帖子列表不重复计数，停用账号单列。

尚未在共享开发库切流，也未用真实流量评估用户主页空号比例或测量生产吞吐。本轮的 Redis 故障演练仅中断单个应用节点的订阅，未停止虚拟机 Redis 或 Broker。

本次命令输出保存在工作区的 `.local/phase4-acceptance.log`、`.local/phase4-default-regression.log`、`.local/phase4-frontend-unit-final.log`、`.local/phase4-frontend-final.log` 和 `.local/phase4-browser-final.log`。
