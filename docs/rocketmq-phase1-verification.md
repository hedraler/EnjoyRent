# RocketMQ 一期验收记录

验收日期为 2026-11-29。本期交付房东接受预约后的租客站内信，以及原付款超时消息的提交后投递。一次接受仍由现有 Spring Boot 单体和同一个 MySQL 事务办理。

## 写入和消费归属

| 环节 | 负责组件 | 可观察结果 |
| --- | --- | --- |
| 接受预约 | `BookingService.accept` 同步重检推广授权、调用 `WalletLedgerService` 预留预算、通过 `OperationAudit` 写审计 | `booking`、预算预留、`BOOKING/ACCEPT` 和一行 `booking_outbox` 同时提交或回滚 |
| 提交后投递 | `infrastructure.messaging.BookingDelivery`、`RocketMqClients` 和 `booking.mq` 的业务适配器 | 两个有界队列分别投递。普通消息使用原审计 ID，延时消息使用原预约 ID 和付款截止时间 |
| 站内信 | `support.notice.BookingNoticeInbox` 替代异步路径中原 `PromotionEventService.event` 直接写通知的调用 | 普通消费组按 `(user_id, event_id)` 写入原租客的 `notification`，重复消费保留 `read_at` |
| 到期检查 | 付款超时消费组调用 `BookingService.timeoutFromMessage`；`BookingJobs` 保留数据库到期补查 | 到期的待付款预约只过期一次，已付款预约保持原状态。真实 MQ 检查单独写 `MQ_TIMEOUT_CHECK` |

部署顺序、两个 Topic、消费组开关和管理员按 Key 恢复的方法见[运行手册](runbook.md#预约接受通知和付款到期消息一期)。当时新库和旧库分别使用[建表脚本](../infra/sql/create_booking_tables.sql)和[增量迁移](../infra/sql/migrate_booking_accept_notice.sql)。当前按[数据库初始化与恢复指南](数据库初始化与恢复指南.md)执行。

## 故障验证

下列编号来自一次独立随机测试库，Topic 为 `enjoy-rent-accept-374fbd70e7564b74` 及其 `-notice` 普通主题。编号只用于对应本次验收日志。

| 场景 | 测得结果 |
| --- | --- |
| 前两次确认回写碰到真实 MySQL 行锁 | `BOOKING_ACCEPTED_11` 发送一次。两次 `mark-sent` 得到错误码 1205，第三次独立事务成功。正常接受通过 MockMvc 的生产 Controller 入口进入，业务补查关闭 |
| Broker 已确认、尚未写回时退出 | 独立发送 JVM 在 `SEND_OK` 后以测试退出码 73 强制结束。恢复前数据库仍是待发。另一实例首次连接成功后补发 `BOOKING_ACCEPTED_7`；真实消费者收到了两个不同 Broker 消息 ID，原租客收件记录计数为 1 |
| 租客已经付款 | `BOOKING_2` 的迟到检查写审计，预约仍为 `PAID`，预约款支付流水一笔 |
| 只停站内信消费组 | 预约 4 接受成功，有到场预算预留和接受审计。付款检查先消费并关单，站内信计数为零。原消费组恢复后，`BOOKING_ACCEPTED_18` 对应的租客通知为一条 |
| 启动时客户端连不到 MQ | 使用本机断开的 NameServer 连接模拟连接故障，期间接受事务可提交。恢复连接后自动遍历遗留任务，未对共享 Broker 做停机演练 |
| 预算不足或原授权已撤销 | 接受返回冲突，预约保留 `REQUESTED`，对应接受审计、两项待办和预约奖励预留计数均为零 |
| 持续 1205、重复消费、数据库补查 | 真实行锁耗尽四次回写后，按原 Key 恢复成功，同进程已确认的消息只回写。复投保留原已读时间。付款锁与发件箱锁分别验证；开启补查时仅产生一次实际关单和预算释放 |
| 增量迁移 | 在隔离旧表执行增量，原超时标记、发送次数和确认时间保留。历史通知标记为空；新字段的配对、状态值和唯一来源约束已验证 |

[真实 Broker 与进程退出测试](../backend/src/test/java/com/enjoyrent/wallet/BookingBrokerRecoveryIT.java) · [真实 MySQL 故障与迁移测试](../backend/src/test/java/com/enjoyrent/infrastructure/messaging/BookingDeliveryPersistenceIT.java) · [管理员接口测试](../backend/src/test/java/com/enjoyrent/booking/BookingOutboxAdminWebTest.java)

## 验证范围

后端单元、MockMvc 与隔离数据库回归共 202 项，201 项通过，1 项既有文件符号链接测试因 Windows 进程权限跳过。另行运行的 2 项真实 RocketMQ 集成测试均通过。两组均为零失败、零错误。发件箱数据库用例还覆盖通知执行器拒绝入队时，付款消息仍成功发送。

业务读写使用随机 MySQL 库和独立 RocketMQ 主题、消费组。真实 Broker 用例关闭数据库到期补查，数据库补查另用实际 Spring 调度器验证。业务库的部署迁移和正式主题的创建由上线操作执行。

## 单实例真实 HTTP 验收

运行 `infra/scripts/Test-BookingMqPhase1.ps1 -WithHttp`，`WorkflowLiveIT` 通过。按不同用例计，一期三组测试合计 205 项，204 项通过、1 项跳过、0 失败。重复执行同一用例按一项计。

| 通过真实接口办理的业务 | 实际结果 |
| --- | --- |
| 房东接受，租客查看业务收件箱 | 租客从 `GET /api/me/business-notices?onlyUnread=true` 读到一封“看房预约已确认”，从详情读到自己的预约编号和状态。另一租客访问同一封信返回 404 |
| 两笔预约分别付款、等待超时 | 仅在隔离库内把这两笔预约的付款期限设为 12 秒。两个发件箱的目标时间均与各自的 `payment_deadline` 一致。真实延时消息将未付款预约改为 `EXPIRED`，已付款预约仍为 `PAID`，房东保留对应的 2,000 分预留 |
| 重复投递未付款预约的到期消息 | 同一预约收到至少两次真实 MQ 检查，只产生一次 `PAYMENT_TIMEOUT`，最终钱包核对一致 |
| 推广、到场及成交 | 推广报价、接受、发帖归因、预约付款、到场核验、退款、双方凭证与管理员审核通过。测试在隔离库提前奖励到期并调用原结算服务，重复结算后创作者净入账仍为 101,388 分 |

最后一轮监听 `127.0.0.1:57419`，日志记有 `WORKFLOW_LIVE_HTTP_AND_REAL_MQ_VERIFIED=true`。测试进程退出后独立核对了监听端口、随机 MySQL 库、Redis 工作流键、上传临时目录、RocketMQ Topic、消费组及偏移量，本次资源的剩余计数均为零。脚本现在先撤下测试 Topic，再删除消费组，并核对 Broker 持久化的注册和偏移量。完整断言见[真实 HTTP 工作流测试](../backend/src/test/java/com/enjoyrent/wallet/WorkflowLiveIT.java)。

## 2026-12-02 缓存一期联调回归

当时在 Windows 上使用 JDK 21，MySQL、Redis、NameServer 和 Broker 同处于另一台开发主机，对应端口为 13306、16379、9876 和 10911。测试启动时以同机 MySQL 的 UTC 校准测试 JVM 内的付款时钟。两轮实测偏移分别为 −99,640,923 ms、−99,639,337 ms。日常部署默认采用系统 UTC。

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。当前脚本直接连接 Docker Desktop 发布的回环端口，最新测试见 [RocketMQ 专项验收](RocketMQ专项验收.md)。

```powershell
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi -WithHttp
```

`-UseBrokerApi` 复用脚本生成的随机命名空间和相同业务用例，通过项目已有的 RocketMQ 客户端定向建立 DELAY、NORMAL 主题并清理本轮资源。以下数字属于原验收记录。两个业务套件共通过 3 项，零失败、零跳过。另有每轮各两次的资源准备和清理检查。

| 实测链路 | 结果 |
| --- | --- |
| 提交后恢复和重投 | 隔离主题前缀 `enjoy-rent-accept-287c8c28b9924d03`。子 JVM 获得发送确认后退出，两个不同的 Broker 消息 ID 都投递了 `BOOKING_ACCEPTED_7`，租客最终只有一封。另一次确认回写在两次行锁超时后成功。 |
| 暂停通知消费 | 预约 4 在通知组暂停期间完成接受和到期检查。Broker 报该组积压 1 条，恢复启动后 1,673 ms 租客收件，随后核对积压为 0。事件为 `BOOKING_ACCEPTED_18`。 |
| 已读与已付 | 隔离主题前缀 `enjoy-rent-accept-b87e23be156547c7`，真实 HTTP 端口 50548。租客将预约 3 的确认通知标为已读，真实重投 `BOOKING_ACCEPTED_21`，消费完成后仍只有一封，原毫秒精度已读时间相等。迟到检查后预约维持 `PAID`，一笔付款为 5,000 分。 |
| 重复到期检查 | 真实重投 `BOOKING_2`，隔离库记录至少两次 MQ 检查。未付预约最终为 `EXPIRED`，只有一次实际关单、一次 2,000 分预算释放，钱包对账一致。 |
| 测试时间窗 | HTTP 首笔预约验证默认 15 分钟付款期限。等待真实 Broker 到期的两个用例分别在随机测试库将期限缩至 8 秒、12 秒。定时消息按接受事务保存的绝对截止时间送出。 |

两个随机 MySQL 库都在测试结束时清除。HTTP 测试清理本轮 Redis 命名空间和上传临时目录。移除 Topic、消费组及偏移后，客户端按名称逐一核对 Broker 和 NameServer 上的业务主题、重试与死信主题，以及两组消费偏移，剩余计数为零。该模式用 Broker 删除消费组的成功响应确认注销，并直接查询偏移进行复核。[隔离资源检查](../backend/src/test/java/com/enjoyrent/wallet/BookingMqNamespaceIT.java)
