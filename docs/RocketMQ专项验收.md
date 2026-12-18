# Windows 本机 RocketMQ 专项验收

本项目使用 Docker Desktop 的 `desktop-linux` 引擎与 `enjoy-rent-dev` Compose 项目。NameServer 监听 `127.0.0.1:9876`，Broker 的主端口与 VIP 端口分别为 `10911`、`10909`。[Dashboard](http://127.0.0.1:8082/) 与 Broker 共享容器网络，Windows Java 进程和 Dashboard 都能访问 NameServer 返回的回环地址。

## 复现步骤

在项目根目录的 PowerShell 中，先按[部署指南](Windows本地开发环境部署指南.md)完成首次启动、初始化数据库、生成本机配置。下面三个命令按顺序执行。第三个命令会短暂停止本项目的消息收发和 Dashboard，应在允许中断消息服务时单独运行。

```powershell
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi
.\infra\scripts\Test-BookingMqPhase1.ps1 -WithHttp
.\infra\scripts\Test-RocketMqRestart.ps1
```

- `-WithHttp` 选择随机回环端口的真实 HTTP 工作流，默认运行非 Web 的连接、行锁、故障恢复专项。`-UseBrokerApi` 指定由现有 Java 客户端管理随机主题，省略时调用本项目容器内的 `mqadmin`。
- 脚本复用 `Common.ps1` 的 JDK 21、Compose 双文件和项目名。测试账号仅使用 `MYSQL_TEST_USER` 与 `MYSQL_TEST_PASSWORD`，随机库名为 `enjoy_rent_wallet_test_` 加 32 位十六进制串。子进程通过匿名管道接收数据库连接参数，Maven 参数与子 JVM 命令行均不含密码。
- 每轮新建 `enjoy-rent-accept-` 加 16 位随机十六进制串的 DELAY 主题，以及同名前缀附加 `-notice` 的 NORMAL 主题。退出时仅清理该前缀本轮所建主题、对应的重试与死信主题、两组及其消费偏移。没有全局删除或清卷步骤。

## 业务消息清单

下表省略了开发应用主题和消费组的 `enjoy-rent-` 前缀。浏览器测试应用的主题前缀为 `enjoy-rent-browser-`，消费组按 [Start-Backend.ps1](../infra/scripts/Start-Backend.ps1) 生成，采用 `browser-` 加小写、以连字符分隔的配置名，付款到期组还附加 `-consumer`。生产者由 `RocketMqClients` 创建，以预约组名前缀加 `-producer` 命名。普通业务事件由 `DomainOutbox` 保存引用，预约消息与房源创建事件保留各自的发件箱逻辑。

| 主题 | 类型 | Tag | 消费组 |
| --- | --- | --- | --- |
| booking-payment-timeout | DELAY | BOOKING_V1 | booking-v1-consumer |
| booking-events | NORMAL | BOOKING_ACCEPTED | business-notice-v1 |
| property-events | NORMAL | PROPERTY_CREATED_V1 | property-bloom-v2 |
| social-events | NORMAL | PropertyInteraction、UserFollowed | social-notifications-v1，property-stats-invalidation-v1 仅处理前者 |
| post-events | NORMAL | POST_CREATED、POST_RANK_CHANGED | post-rank-v3，post-bloom-v1 仅处理前者 |
| workflow-due | DELAY | INTENT_DUE、REWARD_DUE | workflow-due-v3 |
| conversation-events | NORMAL | MessageStored、ConversationCreated、ConversationRead、OwnerChatHintStored | chat-push-v1，chat-inbox-v1 仅处理 MessageStored |
| workspace-events | NORMAL | BookingChanged、LeaseBillingChanged、RewardSettled、RewardReversed | owner-summary-v1 处理前两种，creator-summary-v1 处理后两种 |

## 故障恢复

已有预约发件箱的 `SENT` 只表示 Broker 确认接收。先在 Dashboard 查看对应消费组、积压和重试主题，再按原事件 Key 核对数据库中的接受审计、发件箱及租客通知。若发件箱仍有待发送任务，修复连接或行锁问题后，可使用管理员身份调用 `POST /api/admin/booking-outbox/{eventId}/retry`，参数采用原 `BOOKING_ACCEPTED_审计编号` 或 `BOOKING_预约编号`。HTTP 202 表示任务已入队，需继续核对发送标记、消费记录和实际业务状态。不要删除消费组、重置业务偏移或直接修改资金账本。

重启脚本在唯一队列发送两条不同消息，只提交第一条的消费进度，并确认消费偏移已写入本项目持久卷。它停止 Dashboard 后重启 Broker，再启动原 Dashboard。第二个 JVM 不创建发送端，读取 Broker 保存的进度，顺序消费第二条消息，逐项比对首次发送确认中的消息 ID、队列位置、Tag、Key 和原始正文。脚本还核对容器启动时间、同一卷、未重启的 NameServer、Dashboard 的路由与队列范围，并等待原有在线业务组重新连接。

本专项覆盖 Compose 容器重启。Broker 配置为 `ASYNC_MASTER` 与 `ASYNC_FLUSH`，本机单节点没有跨主机副本，验收不保证瞬时断电或磁盘损坏时零丢失。

## 2026-12-16 实测

业务测试关闭数据库到期补查，使用真实 MySQL、RocketMQ 生产者与监听器。锁、短期限、首次拒收和发送前失败只在随机测试环境注入。下列记录使用北京时间。

| 检查项 | 实测证据 |
| --- | --- |
| 非 Web 业务恢复 | 首轮前缀后缀 `bec5a6732ac64edf`。2 项业务断言通过。独立子 JVM 获得 `SEND_OK` 后以 73 强制退出，恢复时同一接受事件收到两条不同消息，最终仅一封来信。两次行锁超时后第三次回写成功，仅发送一次。 |
| 定向恢复、消费重试 | 首轮 `BOOKING_ACCEPTED_15` 发送前故意失败。测试通过原 `BookingDelivery.replay` 入口按 Key 唤醒待办，第一次真实投递被拒收。约 10 秒后日志显示 `deliveryAttempt=2`，重试主题有 1 条记录，实际通知 1 条。单停通知组期间积压 1 条，恢复后 1,639 毫秒收件，最终积压 0。 |
| HTTP 工作流 | 前缀后缀 `c9368c49f61342de`，本机端口 51937，1 项通过。首笔预约核对默认 15 分钟支付期，另两笔隔离夹具使用 12 秒。未付款只关单一次并释放 2,000 分，已付款保留唯一 5,000 分支付。重复投递保留已读时间，非收件人读信得到 404。该轮还覆盖推广归因、核验、退款、合同审核、奖励结算与账本核对。 |
| 首次真实重启 | 前缀后缀 `dd7a5edf6de5414e`。16:19:27 Broker 重新启动，16:19:29 Dashboard 重新启动，NameServer 未重启。第二个 JVM 读到重启前确认的 `A9FE11DD3EE86BC7C05450BF58120001`，进度从 1 前进到 2。业务应用两端健康检查均为 UP，随后 24 组在线。 |

### 首轮发现及纠正

- 旧版故障注入进程写死了数据库管理账号，改为经匿名管道沿用本次随机库的受限账号。两轮业务脚本都拒绝与测试配置冲突的外部凭据。
- 首轮非 Web 业务断言通过后，Broker API 报告已无路由和偏移，但文件核验仍发现两条订阅登记，脚本按失败退出。首次重启验收也在稍后的复核中发现测试通知组重新出现。对这三条本轮登记分别定向注销，复查无残留。新脚本检查当前 `subscriptionGroup.json` 和 `consumerOffset.json`，只对仍存在的本轮精确组名重试，最多三轮，并要求连续 20 秒核对无登记。
- 首次重启后 Dashboard 已显示探针队列范围 0 至 2，16:19:54 业务主题配置接口仍报 `Broker not found`，整轮脚本因此失败。稍后单独复查 16 个业务主题的配置与路由均正常。修订脚本保留所有断言，给配置接口单独的 90 秒就绪窗口，并核对开发与浏览器测试两套原有在线消费组。
- Dashboard 2.1.0 默认的 `consumer/groupList.query` 使用内存缓存。独立复查时，Broker 已无对应订阅与偏移，默认列表仍显示一个在线数和积压均为 0 的探针组。专项脚本改用 `consumer/group.refresh.all` 刷新展示数据，核对在线组和清理结果。该接口不修改消费偏移。

### 最终回归

| 套件 | 结果 | 依据 |
| --- | --- | --- |
| `BookingBrokerRecoveryIT` | 2/2 | 前缀后缀 `b59f2f5b7d3244b5`。原事件重投 1 次，通知 1 条。暂停消费组积压从 1 条回落到 0，恢复后 1,636 毫秒完成收件。随机数据库清理标记为真。 |
| `WorkflowLiveIT` | 1/1 | 真实随机端口、独立 Redis、随机库，使用容器内 `mqadmin` 管理命名空间。临时端口已关闭，工作流测试 Redis 前缀剩余 0 个键。 |
| `RocketMqBrokerRestartIT` | 2/2 | 前缀后缀 `5245d4af9e3c4894`。16:26:36 Broker 重启，16:26:37 Dashboard 重启，NameServer 启动时间未变。两个 JVM 分别确认与读回 `A9FE11DDA2C06BC7C05450C5F3610001`。Dashboard 重启前后队列偏移范围均为 [0, 2)，Broker 消费偏移 1 → 2，积压 0。 |

按业务测试与探针方法去重共 5 项，0 失败、0 错误、0 跳过。独立资源管理用的 `BookingMqNamespaceIT` 不计入上述数量。第二轮重启后配置接口经过 6 次等待恢复，两套应用合计 16 个主题均通过类型、权限与路由复查，重启前后在线消费组一致，共 24 个。8088 和 18088 的总体状态、MySQL、Redis 均为 UP。

Broker 日志显示，16:29:25 已注销非 Web 验收组，16:29:29 尚未结束的拉取请求触发自动登记。脚本再次按组名注销并核验 20 秒后成功退出。独立复查五轮随机前缀，在 NameServer 主题列表与 Broker 当前的主题、订阅和消费偏移文件中均无残留。刷新后的 Dashboard 和默认查询返回的测试组均为 0，在线业务组均为 24。历史提交日志和备份未作清理。

本机留存的过程记录位于 `.local/mq-check/`，包括 `booking-api.log`、`booking-http.log`、`broker-restart.log`、`broker-restart-final.log` 和 `booking-api-final.log`。这些本地日志不进入版本库。五份记录和独立 JVM 的 `booking-crash-worker.log` 均已核对，未检出本机配置凭据或 JWT。

## 第二轮独立复查

日志均在 `.local/windows-dev/`，本节沿用北京时间。非 Web 两项、HTTP 一项及重启前后探针两项均重新执行，同一测试不跨轮累计。

- `mq-nonweb-second-audit-r1.log` 验证重投后通知只有一条、停组积压 1→0，恢复收件用时 1,646 毫秒。`mq-http-second-audit-r1.log` 中真实预约、关闭未支付订单及已支付保护通过。`phase3-4-messaging-second-audit-r1.log` 的六类补充用例覆盖社交、帖子、审核、到期与两节点投影，其中帖子写入测试专门替换发送动作以检查事务回滚。
- `mq-restart-second-audit-r1.log` 已完成接收和业务恢复，但收尾读 `consumerOffset.json` 时文件正在更换，读取失败。独立复核未发现本轮遗留，`recovery-offset-reread.log` 复查 20 秒通过。专项脚本的 `Get-MqCheckpoint` 现在最多尝试 6 次，仅在 JSON 可解析且含有必需字段时采信。持续缺失或损坏仍返回失败。两个 PowerShell 版本均模拟了文件暂时缺失与内容截断。
- `mq-restart-second-audit-r2.log` 记录前缀后缀 `9eeb5df4795f4f2e`。18:21:44 Broker、18:21:46 Dashboard 启动，NameServer 未变。两个 JVM 发送确认和恢复接收的消息编号均为 `A9FE11DD13086BC7C054512F64560001`，已提交偏移由 1 到 2，积压 0。Dashboard 队列范围仍为 [0, 2)，业务组重连 24 个。只注销本轮随机消费组，20 秒后主题路由和消费偏移遗留为 0，清理标记为真。

## 核对预约到期消息

可在开发库或隔离库分别运行以下只读查询。`booking_outbox.sent` 表示 Broker 已确认接收，`operation_event` 中的 `MQ_TIMEOUT_CHECK` 才说明消息已触发数据库状态检查。正常页面链路不改付款时钟，刚接受的预约会在约 15 分钟后收到检查。取消或已付款的预约仍可能收到原定检查，核对时要分别看投递、关单和资金变动。

```sql
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
WITH checks AS (
    SELECT subject_id AS booking_id,
           MIN(CASE WHEN action='MQ_TIMEOUT_CHECK' THEN created_at END) AS first_seen,
           SUM(action='MQ_TIMEOUT_CHECK') AS checks_received,
           SUM(action='PAYMENT_TIMEOUT') AS expired_events
    FROM operation_event
    WHERE subject_type='BOOKING' AND action IN ('MQ_TIMEOUT_CHECK','PAYMENT_TIMEOUT')
    GROUP BY subject_id
)
SELECT COUNT(*) AS scheduled,
       COALESCE(SUM(o.sent=FALSE OR o.accept_notice_status='PENDING'),0) AS unsent,
       COALESCE(SUM(c.first_seen IS NULL AND o.deliver_at>CURRENT_TIMESTAMP(3)),0) AS not_due,
       COALESCE(SUM(c.first_seen IS NULL AND o.deliver_at<=CURRENT_TIMESTAMP(3)),0) AS due_unseen,
       COUNT(c.first_seen) AS received_orders,
       COALESCE(SUM(c.checks_received),0) AS audit_records,
       COALESCE(SUM(c.first_seen<o.deliver_at),0) AS early,
       COALESCE(SUM(c.expired_events>1),0) AS repeated_close,
       (SELECT COUNT(*) FROM domain_event_outbox WHERE status='PENDING') AS pending_domain
FROM booking_outbox o LEFT JOIN checks c ON c.booking_id=o.booking_id;
ROLLBACK;
```

- `not_due` 是将来到期的消息，按原期限等待。`due_unseen` 可能是刚到期尚未提交的消息。如果持续存在，检查消费组、重试、应用日志、发件箱和数据库状态。不要通过修改到期时间或消费偏移消除差异。
- `received_orders` 按预约去重，`audit_records` 统计已记录的实际检查。重复投递可以保留多次检查痕迹，不应重复关单、释放或退款。`repeated_close` 统计多次关单事件，资金另按[数据库核账查询](数据库初始化与恢复指南.md#逐笔核对预约款与钱包)核对。
- `pending_domain` 统计所有其他业务发件箱中待投递的记录。若仅此项非零，先按事件类型和聚合编号定位。后台作业运行时以连续观察和业务回读为准，单次快照不能证明每个消费组均无积压。

## 12 月 17 日到期与整组停启复核

日常隔离应用保持 15 分钟时限。`.local/windows-dev/ledger-mq-r18-pending.log` 记录已有 22 笔收到，最后 1 笔距到期还有 533 秒。等到约定时刻后，`delay-guide-before-restart.log` 中 23 笔均有对应到期审计，未到期、到期未见、提前、重复关单、未发送和其他业务待投递都为 0。整组停启后，`delay-guide-after-restarted.log` 与 `ledger-mq-after-restarted.log` 核对相同的 23 个预约和 23 条处理记录。开发库没有预约付款事件。另查 14 笔未接单即取消的分间预约，均没有付款超时任务。

这一组核对的是日常后端在真实等待时间内的业务结果。定时补查仍然开启。消息来源、重投、失败重试及 Broker 单独重启的证据见前文的隔离专项。
