# 享租客 RocketMQ 四期开发方案

确认日期为 2026-11-29。本文供开发会话实施，文中的验收项是待验证的交付条件。

享租客沿用 Spring Boot 模块化单体和同一个 MySQL 数据源。业务模块在本地事务中完成状态变更、必要审计和待发记录。提交成功后立即投递 RocketMQ。通知、工作台和推送各自消费已经发生的业务事实，到期消息交给原业务模块加锁复查。

| 期次 | 主责与协作模块 | 交付范围 | 主要完成标志 |
| --- | --- | --- | --- |
| 一期 | `booking` 办理预约，`promotion` 与 `wallet` 同步协作，`support.notice` 消费，`infrastructure.messaging` 投递 | 房东接受预约、租客站内信、已有付款超时消息的首次投递 | 取消 5 秒发件箱轮询，两个任务独立投递，通过锁超时、重启和重复消费验收 |
| 二期 | `booking`、`promotion`、`support` 的申诉业务发布事件，`support.notice` 消费，共用消息层提供通用 Outbox | 预约后续动作、意向、合同、租金、推广、奖励和申诉通知 | 每次事件独立保存与恢复，切换期间旧待办可排空，交易和账本保持原子性 |
| 三期 | `catalog.post` 与 `support.social` 发布互动，`support.social` 生成互动通知，`booking` 执行到期检查 | 房源互动、用户关注及到期任务 | 接收人正确，旧延时消息无法推动已失效的状态变化，退款与抵租只处置一次 |
| 四期 | `support` 负责收件箱及私信，`owner` 与 `promotion` 各自负责工作台汇总 | 收件箱查询、按需接入的工作台汇总、多实例私信推送 | 列表与未读数可独立查询，跨节点收发、断线补齐、权限和去重通过验收 |

## 当前仓库与事务边界

- `BookingService.accept()` 在事务中按需预留到场奖励、写 `ACCEPTED` 和 `payment_deadline`，向 `booking_outbox` 插入一行，再通过推广模块记录 `BOOKING/ACCEPT`。目前 `PromotionEventService.event()` 同时写 `operation_event` 和参与人站内信。[预约服务](../backend/src/main/java/com/enjoyrent/booking/service/BookingService.java) · [审计与通知](../backend/src/main/java/com/enjoyrent/promotion/service/PromotionEventService.java)
- `BookingMq.dispatch()` 默认每 5 秒选取 `sent=FALSE` 的发件箱行，向延时 Topic 发送预约 ID，收到 `SEND_OK` 后更新 `sent`。`BookingJobs.scan()` 默认每 30 秒检查六类已到期业务。**移除前者的固定轮询，保留后者按真实业务状态到期补查的能力。** [MQ 适配器](../backend/src/main/java/com/enjoyrent/booking/mq/BookingMq.java) · [到期补查](../backend/src/main/java/com/enjoyrent/booking/job/BookingJobs.java)
- 同步事务继续保证推广来源快照与授权重检、到场和成交预算预留、同租客与同认证产权人的 30 天到场去重、50 元独立预约款记账、首期租金抵扣与合同生效、奖励结算与钱包流水。房东审核与授予角色一起提交，详情和私有文件访问按当前权限校验。房东疑似爽约申报与租客收件箱告知同步落库，保障从告知起算的 48 小时说明期。[已确认业务规则](confirmed-decisions.md) · [首期租金事务](../backend/src/main/java/com/enjoyrent/booking/service/RentService.java)

## 模块拆分与代码归属

后端以 `com.enjoyrent` 下的**七个一级业务模块**组织代码，共用消息能力逐期落在建议包 `com.enjoyrent.infrastructure.messaging`。各模块共用现有 Spring Boot 应用和 MySQL 数据源，按下表调整服务调用、事件入口和数据写入职责。四期分别在相应业务接入时实施这些改动。

| 业务模块 | 负责的数据与业务入口 | 跨模块协作与事件归属 |
| --- | --- | --- |
| `identity` 身份与权限 | 账号、角色、JWT 登录及撤销。[账号服务](../backend/src/main/java/com/enjoyrent/identity/service/AuthService.java) | 请求处理和私有推送通过现有认证链核验身份。业务角色授予随对应审核或开通事务生效 |
| `owner` 房东资质 | 房东申请、认证产权人、房东档案和资质审核。[房东认证服务](../backend/src/main/java/com/enjoyrent/owner/service/OwnerApplicationService.java) | 审核通过和授予 `OWNER` 同步提交。`owner.workspace` 可消费预约、合同事实来更新房东工作台 |
| `catalog` 房源 | `rental_property`、`rental_unit`、`property_revision` 及房源点赞、收藏、评论。[房源服务](../backend/src/main/java/com/enjoyrent/catalog/service/PropertyService.java) | `catalog.post` 发布房源互动，由 `support.social` 消费并生成互动通知。发现页确需索引时，由 `catalog` 发布上架、下架、复审事实。公开可见性与出租单元当前可用性仍在业务入口校验 |
| `promotion` 推广合作与归因 | 创作者社区帖 `community_post` 及社区帖评论、`cooperation` 报价授权、`promotion_touch` 及推广来源选择。[推广来源服务](../backend/src/main/java/com/enjoyrent/promotion/service/PromotionSourceService.java) | 创建预约时同步固定最近 60 天的有效来源，接受前同步重检授权。合作状态变更发布到 `enjoy-rent-promotion-events`。创作者工作台可订阅奖励事实以更新收益汇总 |
| `booking` 租赁交易 | 分为预约与到场、成交合同与租金、推广奖励三个业务单元，数据分工见下表 | 各单元发布已经提交的交易事实。到期消息交回对应单元重查并决定是否关单、退款或结算 |
| `wallet` 推广钱包 | `wallet_account`、`wallet_reservation`、`wallet_transaction`、`wallet_entry` 的余额与账本写入。[钱包账本服务](../backend/src/main/java/com/enjoyrent/wallet/service/WalletLedgerService.java) | 交易单元通过 `WalletLedgerService` 在当前事务内预留、释放、结算或冲正。`RewardSettled`、`RewardReversed` 由确认奖励结果的 `booking` 奖励单元发布 |
| `support` 用户服务与运营 | `support.notice` 负责业务通知与收件箱。`support.social` 负责关注关系与互动通知。私信由 `SupportService.send` 和 `support.share` 保存，`support.websocket` 推送，`SupportService.resolve` 处理申诉结案 | 业务通知消费者写 `notification`，互动通知消费者写 `social_notification`。私信与分享发布 `MessageStored`，申诉结案发布 `SupportCaseResolved`。私信提醒与在线推送使用各自的消费组 |

### `booking` 内的三个业务单元

| 单元与现有服务 | 业务数据与同步边界 | 代表事件 |
| --- | --- | --- |
| 预约与到场，`BookingService`、`DepositService` | `booking`、`attendance_window`、`booking_payment`、`deposit_transaction`、`deposit_entry`，以及一期专用 `booking_outbox`。50 元预约款的支付、退款、抵租和补偿走独立预约款账本。[预约款服务](../backend/src/main/java/com/enjoyrent/booking/service/DepositService.java) | `BookingAccepted`、`BookingExpired`、到场核验结果 |
| 成交合同与租金，`LeaseService`、`ContractService`、`RentService` | `lease_intent`、`lease_contract`、`rent_bill`、`rent_payment`。首期付款按需调用预约款服务抵扣，并在同一事务激活意向与合同 | `ContractActivated`、`RentBillDue` |
| 推广奖励，`RewardService` | 到场或成交在原事务中判定资格并登记 `reward_claim`。奖励单元负责异议期、核查、结算和 `reward_reversal`，涉及钱包的分录由 `wallet` 在同一事务完成 | `RewardSettled`、`RewardReversed` |

### 共用消息设施与依赖方向

`infrastructure.messaging` 负责 RocketMQ 客户端生命周期、序列化、提交后投递、单事件锁超时重试、启动恢复、定向重放与监控。二期在这里实现通用 Outbox 的存取和投递。一期由 `booking.mq` 适配已有 `booking_outbox`、组装预约消息并将到期检查交给 `BookingService`。客户端连接与重试可共用，消息处理代码由能判断业务结果的模块提供。根包 `mq` 里的收发程序用途是演示。[已有业务适配器](../backend/src/main/java/com/enjoyrent/booking/mq/BookingMq.java) · [延时消息演示](../backend/src/main/java/com/enjoyrent/mq/DelayMessageProducer.java)

生产模块定义事件名称、版本和载荷，消费模块按契约更新自己负责的数据。同步调用由发起用例编排，沿用现有事务和锁顺序。例如房东认证由 `owner` 办理，房东接受预约由 `booking` 办理，租客站内信由 `support.notice` 生成。`common`、`health`、`infrastructure.file` 分别提供已有公共能力、健康检查和文件服务。

```mermaid
flowchart LR
    B["booking · 接受预约"] -->|"同步重检授权"| P["promotion"]
    B -->|"同事务按需预留预算"| W["wallet"]
    B -->|"同事务登记两个待发任务"| O[("booking_outbox")]
    O -->|"booking.mq 提交后按任务读取"| M["infrastructure.messaging"]
    M --> Q["RocketMQ"]
    Q -->|"BookingAccepted"| N["support.notice · 写租客收件箱"]
    Q -->|"15 分钟付款检查"| T["booking · 加锁重查预约"]
```

## 一期 · 房东接受预约与租客通知

### 数据与消息契约

继续使用以 `booking_id` 为主键的 `booking_outbox`。该模型适用于当前每笔预约只有一次成功接受的规则。同步更新新库建表脚本，并为已有数据库提供增量迁移。[预约表结构](../infra/sql/create_booking_tables.sql) · [通知表约束](../infra/sql/create_support_tables.sql)

| 字段 | 语义与迁移 |
| --- | --- |
| 现有 `deliver_at`、`sent`、`sent_at`、`attempts` | 专属付款超时消息。`deliver_at` 是绝对时间，现有 `attempts` 随发送确认回写递增。即时通知的 SQL 重试次数单独记录 |
| 新增 `accept_notice_event_id` | 可空 `BIGINT`，保存本次 `ACCEPT` 的 `operation_event.id`，供回写、补发和收件箱外键使用 |
| 新增 `accept_notice_status` | 可空，只取 `PENDING`、`SENT`。历史记录默认 `NULL`，启用异步投递后的新接受动作写 `PENDING`。建议为 `(accept_notice_status, booking_id)` 建索引，供启动恢复分页 |
| `SENT` 的含义 | Broker 已确认接收。通知是否对租客可见，以消费者提交的 `notification` 记录为准 |

| 任务 | Topic、Tag 与消费者 | 任务标识 |
| --- | --- | --- |
| 预约已接受的即时通知 | 建议普通 Topic `enjoy-rent-booking-events`，Tag `BOOKING_ACCEPTED`，业务通知消费组 `enjoy-rent-business-notice-v1` | 消息 Key 与 `eventId` 使用 `BOOKING_ACCEPTED_<审计ID>`。`operationEventId` 单独保留数字类型，用来写 `notification.event_id` |
| 付款到期检查 | 沿用 `enjoy-rent-booking-payment-timeout`，类型 `DELAY`，Tag `BOOKING_V1`，沿用既有消费者和订阅协议 | 消息正文为十进制预约 ID，Key 为 `BOOKING_<预约ID>`，目标时间是接受时写入的 `payment_deadline` |

下例中预约 4201 在 02:00 UTC 被接受，原付款截止时间是 02:15 UTC。

```json
{
  "eventId": "BOOKING_ACCEPTED_78109",
  "eventType": "BookingAccepted",
  "schemaVersion": 1,
  "operationEventId": 78109,
  "bookingId": 4201,
  "tenantUserId": 317,
  "occurredAt": "2026-11-29T02:00:00.000Z",
  "paymentDeadline": "2026-11-29T02:15:00.000Z"
}
```

首次发送和恢复都从已提交的原审计、原租客和原截止时间构造事件，沿用相同的 ID、发生时间和接收人。MQ 字段限于消费所需数据，身份证明、合同凭证、令牌和私信正文留在有权限的业务存储中。

### 从接受预约到写入收件箱

1. **同事务登记。** `BookingService.accept()` 同步重检 `promotion` 的授权，按需调用 `wallet` 预留预算。为 `BOOKING/ACCEPT` 提取只追加操作审计并返回主键的入口，可在已有 `common.business` 暴露契约并复用 `PromotionEventMapper` 的主键回填。已迁移动作直接调用该审计入口，使用返回的 ID 写 `booking_outbox` 的通知待办，同时登记付款超时任务。原 `PromotionEventService.event()` 可复用同一审计实现，为尚未迁移的动作继续生成通知。保留真实操作主体与 `SYSTEM` 身份校验。事务回滚时，两项待办与审计一起回滚。[主键回填与参与人查询](../backend/src/main/java/com/enjoyrent/promotion/mapper/PromotionEventMapper.java)
2. **提交后立即唤醒。** 在事务内发布本地事件，独立 Spring 监听器通过 `@TransactionalEventListener(AFTER_COMMIT)` 向后台执行器分别提交两项工作。一项提交、发送或执行失败时，另一项仍可启动。线程池拒绝时保留对应待办并记录告警。Broker 网络调用位于业务事务外，HTTP 接受结果取决于 MySQL 提交。[Spring 事务事件](https://docs.spring.io/spring-framework/reference/data-access/transaction/event.html)
3. **替换首次投递入口。** 两项工作均能由正常提交触发后，移除 `BookingMq.dispatch()` 的 5 秒调度。10:00 接受、10:00:05 发送，目标仍为 10:15。恢复时发现目标已过，尽快触发检查。超时消费者调用 `timeoutFromMessage(bookingId)`，锁后重查状态和截止时间，仅对确已到期的 `ACCEPTED` 预约关单并释放一次预算。`MQ_TIMEOUT_CHECK` 只记录检查审计。
4. **消费后确认。** 在 `support.notice` 增加写入消费者，由其在自己的事务中为原租客写 `notification`。`BusinessNoticeService` 承担读取收件箱的职责。使用已有 `UNIQUE(user_id, event_id)` 保证一人一条，仅当冲突确属同一接收人和同一审计事件时按已处理成功。新写入或核实已存在后才确认消费，重复消息保留原 `read_at`。积压恢复后，即使预约已付款或取消也可补齐确认历史，付款入口按当前预约状态和原截止时间展示。
5. **处理启动时的 Broker 故障。** 当前 `BookingMq.start()` 会向外抛出客户端启动异常。将客户端就绪与 HTTP 接受预约的能力解耦，连接恢复后可启动发送和消费。首次投递及一次性恢复独立于 `app.booking.jobs-enabled`，关闭业务补查也能单独验证真实 Broker 投递。

### 锁等待超时如何精确重试

收到普通消息的 `SEND_OK` 后，后台以独立短事务执行条件更新。付款事务锁 `booking` 时，通知回写针对已存在的 `booking_outbox` 行。两个发送任务各更新自己的状态列。

```sql
UPDATE booking_outbox
SET accept_notice_status = 'SENT'
WHERE booking_id = ?
  AND accept_notice_event_id = ?
  AND accept_notice_status = 'PENDING';
```

- 使用 Spring 7 的 `org.springframework.core.retry.RetryTemplate`。重试范围是**一个事件的一步操作**，例如 `markAcceptNoticeSent(bookingId, eventId)`。后台从无活动业务事务的入口调用，外层 `RetryTemplate` 包住内层 `TransactionTemplate`。每次数据库异常先穿过事务边界并回滚，再由外层检查异常链中的 `SQLException.getErrorCode() == 1205`。
- `maxRetries=3` 表示首次一次，额外最多三次，单次任务调用最多执行四次 SQL。退避基准约为 100、200、400 ms，带少量随机抖动，在事务外等待。为后台回写设定单次数据库等待与总耗时预算，计算预算时计入每次 SQL 自身等待锁的时间。三次是本次调用的预算，人工恢复或 RocketMQ 重新投递有各自的执行记录。[Spring 7 重试语义](https://docs.spring.io/spring-framework/reference/7.0/core/resilience.html) · [MySQL 8.4 锁超时处理](https://dev.mysql.com/doc/refman/8.4/en/innodb-error-handling.html)
- `producer.send()` 位于上述 SQL 重试块外。已知 Broker 确认时只重试发送标记。`UPDATE` 返回零行时，核对同一事件已经是 `SENT` 即可幂等结束。记录缺失或事件 ID 不符要记录异常。版本冲突、校验失败和消息格式错误分别走自己的业务处理。批量恢复时在循环内对每条记录设置重试范围。

### 恢复、投产与验收

| 故障时点 | 处理动作 |
| --- | --- |
| 事务已提交，进程在唤醒发送前退出 | 应用启动且 MQ 就绪后，一次性分批遍历遗留任务。即时通知取 `accept_notice_status='PENDING'`，延时消息取 `sent=FALSE`。本轮用游标前进，单条失败留痕后继续处理其他记录 |
| Broker 暂不可用、发送结果未知，或 `SEND_OK` 后进程退出 | 保留对应待办，恢复时按原事件 Key 处理。可核实已成功的按原记录补记，结果不明时幂等重投。租客即使已付款，也能恢复原接受事件 |
| 常驻进程中回写重试耗尽或任务入队失败 | 保留 `PENDING`，告警记录 `bookingId`、`eventId`、任务类型、失败步骤、尝试次数和根因。提供运维按 ID 只处理该条即时通知或超时任务的入口。没有启动或人工触发时，该记录会继续待处理 |
| 消费者提交后未确认，或消息持续处理失败 | 前者依靠消费端唯一键处理重投。后者使用该消费组的重试与死信队列，修复后针对原事件重放。保留发送确认与消费落库两侧的记录 |

上线顺序为增量建表或加列、预建 Topic、部署兼容消费者、启用新写入路径、核对遗留待办。开发 Broker 允许自动创建普通 Topic，付款到期检查的 DELAY Topic 需预建。开发配置默认关闭预约 MQ，生产配置默认开启。建议为显式关闭 MQ 的本地环境保留已有同步通知路径，每次接受按配置选择一个通知入口。已启用 MQ 的环境遇到临时故障时仍登记待办，避免故障期间切换写入方式产生双通知。Topic 和消费组可按环境配置。[应用配置](../backend/src/main/resources/application.yml) · [生产配置](../backend/src/main/resources/application-prod.yml) · [Broker 配置](../infra/rocketmq/broker.conf) · [现有运行说明](runbook.md)

| 一期验收场景 | 可观察的通过条件 |
| --- | --- |
| 授权失效或预算不足 | 预约仍为 `REQUESTED`。该次接受的审计、预算预留和两项消息待办均未提交 |
| 只暂停 `support.notice` 消费组 | 房东仍可接受预约，预算、`ACCEPT` 审计和付款截止时间可查，付款超时任务可独立投递。恢复消费后，原租客恰有一封对应站内信 |
| 正常接受，关闭业务到期补查 | 从正常 HTTP 接受入口即可观察到两个独立消息。租客收到一条通知，未付款预约由真实 Broker 到期触发关单。已付款预约收到迟到消息后保持有效 |
| 付款与通知同时发生 | 一个连接持有预约行锁，另一个连接可更新已存在的发件箱通知标记。预约业务版本不因通知回写而变化 |
| 同一事件的发件箱行锁连续超时 | 用独立 MySQL 连接持有发件箱行锁，控制前两次回写超时、第三次成功。该即时通知的发送调用为一次。另一预约的成功任务不被重新执行。持续超时则本次最多四次 SQL，出现可定位告警 |
| 应用在提交后、发送前退出，或在 `SEND_OK` 后、回写前退出 | 重启恢复能补齐待办。允许重复投递，最终每位接收人只有一条对应站内信，已读时间正确。历史 `NULL` 通知标记不会触发补发 |
| Broker 停机期间接受预约，再恢复连接 | MySQL 提交决定接受结果。分别验证后端在 Broker 离线时可启动、遗留记录可按规定恢复，以及常驻实例可按 ID 修复耗尽任务 |

现有 `WorkflowLiveIT` 会在接受后改测试记录的截止时间并手动调用 `mq.dispatch()`。改造时让隔离测试夹具在首次投递前确定测试截止时间，由真实提交后入口发送，分别验证关闭补查时的 MQ 链路和启用补查时的恢复链路。测试使用独立数据库、普通与延时 Topic 和消费组，保留按事件 ID 核对的发送次数、状态及资金流水。[真实 MQ 验收基线](../backend/src/test/java/com/enjoyrent/wallet/WorkflowLiveIT.java) · [预约事务回归基线](../backend/src/test/java/com/enjoyrent/wallet/WorkflowPersistenceIT.java)

## 二期 · 通用 Outbox 与交易通知

接入合同、账单等一对多事件时新增 `domain_event_outbox`，每个业务事实独占一行。业务模块拥有事件含义，消息基础设施负责保存、投递、一次性恢复和运维重放。复用一期的提交后唤醒、单任务有限退避和消费端幂等机制。

启用房源创建事件后，源事务把创建事实写入 `domain_event_outbox`，提交后执行本机快速补录并唤醒发送端。普通 Topic 默认名为 `enjoy-rent-property-events`，Tag 为 `PROPERTY_CREATED_V1`。独立消费组先验证稳定事件键、消息版本和主库创建事实，再向健康现役代及有效候选代执行幂等的 `RBloomFilter<Long>.add(id)`。消费者复核代号、对象完整性和目标位后才向 Broker 确认。切代、失去许可或 Redis 异常时重新投递。已置位的重复消息也可确认，上界 `H` 由主库整段核对推进。业务通知和交易到期检查沿用各自的持久化约束。[房源事件验收与部署](property-cache-v2-verification.md) · [房源过滤器 Redisson 专项](property-bloom-redisson-plan.md)

**数据契约。** 建议字段为唯一 `event_id`、`event_type`、`schema_version`、`aggregate_type`、`aggregate_id`、`occurred_at`、`payload_json`、`status`、`sent_at`。有关联审计时保存数字 `operation_event_id`，有可靠业务版本时携带 `aggregate_version`。第三期用于延时检查时，再保存可空的绝对投递时间 `deliver_at`。为待发记录的分批读取建立索引。每次业务动作在源事务中创建一次事件 ID，重试、重放与迁移共享该 ID。常态投递由提交后的事件 ID 定点唤醒。不同用途使用独立消费组，同组实例采用一致的订阅条件。

| 发布方与建议普通 Topic | 首批事实与代表事件名 | 下游处理 |
| --- | --- | --- |
| `booking` 预约单元，`booking-events` | 接受、付款、取消、到期关闭、到场核验，如 `BookingAccepted`、`BookingExpired` | `support.notice` 按原参与人和实际状态生成业务通知。迟取消进入核查时，按核查事实发事件 |
| `booking` 合同与租金单元，`lease-events` | 意向创建或过期、签署邀请、合同生效、账单到期或已支付，如 `ContractActivated`、`RentBillDue` | `support.notice` 生成邀请、提醒和交易结果。首期付款、预约款抵扣、意向与合同生效一起提交 |
| `promotion` 合作业务，`promotion-events` | 报价提交、接受、拒绝、撤销，如 `CooperationOffered`、`CooperationRevoked` | `support.notice` 按事件发生时的房东、创作者和操作者确定通知对象 |
| `booking` 奖励单元，`reward-events` | 奖励结算、争议处理、奖励冲正，如 `RewardSettled`、`RewardReversed` | `support.notice` 生成通知，第四期的创作者收益汇总独立订阅。`wallet` 在原奖励事务中记账，消费者各自更新收件箱或汇总表 |
| `support` 申诉业务，`support-events` | 申诉已处理，`SupportCaseResolved` | `support.notice` 通知原举报人，并沿用申诉通知的展示入口。切换时处理 `SupportService.resolve()` 的直接通知写入，申诉结论与后续资金操作分别审计 |

表中 Topic 使用 `enjoy-rent-` 前缀。事件载荷固定业务引用、发生时间和必要参与人，消费端负责文案、去重及排除操作者。已有审计的业务通知继续使用 `(user_id, event_id)`。没有审计 ID 的通知使用独立来源事件键和「接收人＋来源事件」唯一约束。旧通知的 `event_id` 可为 `NULL`，通用字符串事件 ID 应存入相应的来源字段。[合作服务](../backend/src/main/java/com/enjoyrent/promotion/service/CooperationService.java) · [意向服务](../backend/src/main/java/com/enjoyrent/booking/service/LeaseService.java) · [合同服务](../backend/src/main/java/com/enjoyrent/booking/service/ContractService.java) · [奖励服务](../backend/src/main/java/com/enjoyrent/booking/service/RewardService.java) · [申诉入口](../backend/src/main/java/com/enjoyrent/support/SupportService.java)

**按动作切流。** 先部署能识别新旧契约的消费者，再切换该动作的生产入口。以 `BookingAccepted` 为例，新接受动作只登记在选定的一种 Outbox，事件 ID 派生规则与一期相同。待旧生产实例停止写入，通过一次性恢复排空旧通知待办，核对后退役旧通知发送路径。原 `booking_outbox` 的付款超时职责独立运行。回退时也保留已经提交的待办，按原 ID 排空。一次消费涉及多个接收人时，在同一事务内完成各接收人的幂等落库。若另设消费去重记录，它也与业务效果一起提交。

**验收。** 对同一事件重复投递、发送后宕机及新旧版本并行切流分别测试。核对收件人、通知条数、历史已读状态和未完成记录。重放 `RewardSettled`、`RewardReversed` 后，钱包流水和原结算笔数符合原始交易。原事务回滚时没有可投递事件。[合同事务回归基线](../backend/src/test/java/com/enjoyrent/wallet/ContractPersistenceIT.java)

## 三期 · 互动通知与到期任务

2026-12-03 已完成互动消费组、帖子排行与补录组、交易到期处理的隔离联调。[三期验收与部署](phase3-verification.md)

### 房源互动和关注

将 `PropertyPostService → SocialService.propertyActivity()` 的同步调用按动作切换为事件订阅。`catalog.post` 在保存点赞、收藏、评论或回复的同一事务登记事件，提交后投递到 `enjoy-rent-social-events`。`support.social.SocialService` 在关注关系真正建立时登记关注事件。`support.social` 的互动通知消费者写 `social_notification`，使用新增的可空来源事件键及 `(recipient_user_id, source_event_id)` 唯一约束。历史数据沿用原记录。[房源互动入口](../backend/src/main/java/com/enjoyrent/catalog/post/PropertyPostService.java) · [关注与通知](../backend/src/main/java/com/enjoyrent/support/social/SocialService.java) · [互动规则](social-notifications.md)

评论回复在产生时固定房东与被回复作者，去重并排除本人。同一评论请求 ID 重试只产生一个事实。取消关注后再次关注、取消点赞后再次点赞属于新的关系建立动作，获得新的事件 ID。展示时按当前关系、评论删除状态和房源可见性取数据，已下架房源的旧标题或首图不随事件重新公开。

### 到期检查与业务补查

短期新增检查可使用独立 `DELAY` Topic（建议 `enjoy-rent-workflow-due`），用 Tag 区分意向和奖励检查。任务携带业务 ID、预期截止时间及稳定任务键。`booking` 在设置或重排业务期限的原事务内登记待发任务和目标时间，`infrastructure.messaging` 负责投递。定时消费者和 `BookingJobs` 共同调用下表中的原领域入口，由相应交易单元加锁复查，涉及资金时同步调用预约款或钱包服务。时间统一存 UTC，合同自然结束沿用业务时区 `Asia/Shanghai`。

| 期限 | 权威条件与动作 |
| --- | --- |
| 接受后 15 分钟付款 | 一期已接入。只有仍为 `ACCEPTED` 且达到 `payment_deadline` 的预约才过期并释放预算 |
| 意向 24 小时 | `LeaseService.expire` 只对已到 `deadline` 的 `DRAFT` 意向关闭并释放成交预留，进入审核或争议的意向继续冻结 |
| 奖励 48 小时 | `RewardService.settle` 复查 `WAITING` 及 `eligible_at`。争议时保持冻结。复核通过重新给予 48 小时并安排新检查，旧任务按当前截止时间退出 |
| 有效到场 7 天退款 | 到期补查核对 `ARRIVED`、托管款仍为 `PAID`、该预约无有效成交意向，调用 `refundDue`。与首租抵扣竞争时只允许一次实际处置 |
| 租金到期提醒 | 到 `rent_bill.due_at` 后复查账单待付、尚未提醒和合同状态，调用 `RentService.remind`。`notified_at` 表示已登记提醒动作 |
| 合同自然结束 | 按 `end_date` 和当前 `ACTIVE` 状态调用 `RentService.endDue`，结束租期并释放对应出租单元，历史账单可继续查询 |

RocketMQ 5.3.4 源码中 `timerMaxDelaySec` 的默认值为 3 天，部署时核实实际 Broker 配置。7 天退款、远期账单和合同结束先将期限保存在 MySQL，可以在进入允许窗口后投递，或继续按到期索引分批补查。`BookingJobs` 查询的是已经满足条件的业务对象，出站消息的 SQL 锁超时仍按具体事件与步骤退避重试。[5.3.4 定时配置](https://github.com/apache/rocketmq/blob/rocketmq-all-5.3.4/store/src/main/java/org/apache/rocketmq/store/config/MessageStoreConfig.java#L76)

**验收。** 覆盖回复对象是房东、自己回复自己、重复请求、取消再关注、删除评论和下架房源。分别模拟意向已进入审核后旧消息到达、奖励争议及复核后旧消息到达、退款与抵租并发、MQ 检查与数据库补查同时命中。核对实际接收人、预约款流水、钱包预留和奖励最终状态。[互动持久化测试基线](../backend/src/test/java/com/enjoyrent/catalog/post/PropertyPostPersistenceIT.java)

## 四期 · 收件箱、工作台与跨实例推送

本期代码及隔离联调见[四期交付与启用说明](phase4-verification.md)。默认配置继续使用单实例私信路径。

**收件箱列表。** 从 `BusinessNoticeService` 现有列表、未读数和权限条件出发，按接收人保存发生时的业务身份、工作台归属、发生时间、标题摘要、关联类型和跳转所需 ID。列表及未读数直接读取收件箱。详情、支付入口、实时金额与权限由原业务模块复核。旧通知可先使用兼容查询，再分批补齐展示字段，保留原通知 ID 和 `read_at`。验证同一账号兼任租客、房东、创作者时各视角互不串信。[当前收件箱查询](../backend/src/main/java/com/enjoyrent/support/notice/BusinessNoticeService.java)

**工作台汇总。** 按实际查询需要接入。`owner.workspace` 订阅预约、合同或账单事件更新房东接待和账单摘要，`promotion` 的创作者工作台订阅奖励事件更新净收益。两类工作台与 `support.notice` 使用独立消费组。增量累计按源事件 ID 去重，结算增加相应净收益，冲正撤回该笔净收益。覆盖当前状态时校验业务版本，遇到版本缺口或无可靠版本时按权威记录重建对象摘要。发现页需要索引时，由 `catalog` 发布房源上架、下架和复审事件，发现页更新索引并按当前可见性过滤公开结果。[房东工作台](../backend/src/main/java/com/enjoyrent/owner/workspace/OwnerWorkspaceService.java) · [创作者工作台](../backend/src/main/java/com/enjoyrent/promotion/service/CreatorWorkspaceService.java)

**多实例私信。** 单实例可沿用现有提交后推送，多实例启用 `enjoy-rent-conversation-events`。`SupportService.send` 与 `PostShareService` 在消息持久化事务中登记 `MessageStored`，会话创建按需登记 `ConversationCreated`。文字发送的 `MESSAGE_ACK` 表示数据库已提交，帖子分享的 HTTP 响应确认整批卡片与可选附言。每条已保存消息有独立 `messageId`。迁移私信收件提醒时，同时切换两个入口的直接 `INSERT INTO notification`，以来源事件键去重。[文字消息入口](../backend/src/main/java/com/enjoyrent/support/SupportService.java) · [帖子分享入口](../backend/src/main/java/com/enjoyrent/support/share/PostShareService.java)

会话为双方分别固定聊天身份。普通个人主页默认联系对方的 `PERSONAL`，租客与创作者共用个人会话和已读进度。文字、分享和重试均核验当前工作区与会话身份。私信通知组为接收方写入聊天通知。接收端登记为 `OWNER` 时，同账号的租客业务收件箱另外收到一条通往房东工作台的提示。提示不含会话号、对方身份或留言，打开提示不改变聊天已读进度。个人身份收信不会生成此提示。[会话身份和历史迁移](conversations-websocket.md)

`support.websocket` 的独立推送消费组通过 Redis 向 WebSocket 节点分发会话和消息 ID。各节点按账号和会话中登记的本方身份匹配连接，再核验连接的登录状态、角色资格及会话权限。切换时为同一消息选定一个在线推送入口。Redis 在线分发允许短暂错过，客户端在对应工作区按 `messageId` 合并，重连或发现缺口时按原身份从 MySQL 历史补齐。[当前 WebSocket 处理器](../backend/src/main/java/com/enjoyrent/support/websocket/ConversationWebSocketHandler.java) · [分享消息规则](post-sharing.md)

**验收。** 比对新旧收件箱的可见记录、角色范围、已读状态和未读数。用结算、冲正的重复与乱序事件核对工作台汇总。将租客 A 和房东 B 的连接放在两台实例上，让 B 同时打开租客端、房东工作台和创作者工作台。A 发来文字、卡片或附言后，仅房东工作台可查看和回复；B 的租客端业务通知只显示固定提醒，创作者端看不到这条会话。打开提示后房东会话仍未读。再验证 B 回信、角色切换后重试、旧会话深链、重复投递、断线补齐及登录撤销。[现有消息事务测试](../backend/src/test/java/com/enjoyrent/support/SupportMessageTransactionTest.java) · [分享持久化测试](../backend/src/test/java/com/enjoyrent/support/share/PostSharePersistenceIT.java)

## 实施交付与故障定位

每期交付时，标明迁移的原直接调用、负责业务写入的模块、同事务调用的服务、发布事件的入口，以及消费组写入的表。提交对应建表或增量迁移、环境配置、恢复说明和本期验收证据。更新运行说明中的 Topic 类型、Tag、消费组、开关、一次性恢复及按事件重放的用法。记录事件 ID、业务对象、操作步骤、生产端有限重试次数与消费者投递次数，便于分辨「待发送」「Broker 已接收」「消费已落库」。

运维观察最老待发记录的等待时间、消费组积压、死信数量、到期业务处理滞后。尤其关注 15 分钟付款窗口内通知到达的时效。故障演练应能从一个事件 ID 找到业务审计、对应发送标记及目标收件记录，并能核对账本只发生预期的资金变更。
