# 三期交易到期验收

2026-12-03，开发机上的 JDK 21 应用连接当时独立开发主机上的 MySQL 与 RocketMQ。用例新建随机库、专属主题和消费组，跨事务并发使用独立连接。Broker 实际返回的 `timerMaxDelaySec` 为 259200 秒（72 小时）。

`WorkflowDeadlineIT` 1 项、`ContractPersistenceIT` 19 项、`WorkflowPersistenceIT` 46 项全部通过，失败、错误和跳过均为零。工作区日志为 `.local/phase3-workflow-release.log`，对应的数据库、测试主题和消费偏移均已回收。下文的 HTTP 验收单独计数。

同一组中的两个用例增加边界断言后再次通过。已确认意向处于 REVIEW、DISPUTED、ACTIVE 时旧任务均可确认且不改变状态，线下成交后另有一条独立的成交奖励任务。结束日前一天合同仍为 ACTIVE，上海结束日当天转为 ENDED，全部三期账单与首期付款仍可查询。日志为 `.local/phase3-workflow-boundaries.log`。

## 期限与资金

| 链路 | 权威检查 | 隔离验收 |
| --- | --- | --- |
| 预约付款 | 预约行锁内复查 `ACCEPTED` 与 `payment_deadline` | 验证业务设置 15 分钟。实际定时投递用 8 秒夹具。未付到期和重投只释放一笔 2,000 分到场预算；已付收到检查后仍为 `PAID`，仅一笔 5,000 分支付。 |
| 成交意向 | 仅当前期限到达的 `DRAFT` 可过期。意向、合同、待付账单与预算处于同一事务 | 实际创建设置 24 小时。任务登记故障注入后，意向也回滚。提前检查要求重投，争议期间的旧检查正常确认并保留意向。合同用例检查到期后每期未付账单均已取消。 |
| 到场和成交奖励 | 锁预约和奖励，按当前 `WAITING`、`eligible_at` 和任务原定时间决定结算 | 到场、线下成交、线上首付均使用关联预留。到场复核后重新给予 48 小时；旧任务退出，当前任务提前到达时要求重投。再用随机库触发器缩短一次复核至 4 秒。在真实定时消息进入消费组时停在测试屏障，放行后与数据库补查、旧消息及新任务重复检查竞争。结算审计 1 条，预留结算 1 次，净额与费用各 1 条钱包交易。 |
| 有效到场 7 天退款 | 锁住房源及预约，复查 `ARRIVED`、7 天、无 `ACTIVE` 意向，再锁付款行，只有 `PAID` 可以处置 | 将实际到场置于 8 天前，与已签合同首付并发。记录到账本的资金处置和对应分录各一条，金额均为 5,000 分。本轮退款先完成，首租实际支付 100,000 分、抵扣 0。 |
| 分期租金提醒 | 合同为 `ACTIVE` 或 `ENDED`，账单 `PENDING`、到期、尚无 `notified_at` | 连续检查同一账单，只产生一条 `RENT_BILL/DUE` 审计，租客收件箱可打开对应账单。 |
| 合同自然结束 | 上海业务日期达到 `end_date` 且合同仍为 `ACTIVE` | 合同及意向变为 `ENDED`，该单元返回可租；保留历史账单和付款。 |

## 部署与复现

以下说明对应当时的版本升级。当前 Windows 开发环境由启动脚本检查和初始化数据库及主题，安装依据见[数据库初始化与恢复指南](数据库初始化与恢复指南.md)。

先应用[通用 Outbox 迁移](../infra/sql/migrate_phase3_outbox.sql)和[到期查询索引](../infra/sql/migrate_workflow_due_indexes.sql)。后者可重复执行。对新的 `app.phase3.topic.workflow` 建立 DELAY Topic。启用 `app.phase3.enabled` 后，意向与奖励的设置、重排在原事务登记到期任务。`app.phase3.workflow-group` 指定负责处理的消费组，`app.phase3.workflow-consumer-enabled=false` 可独立停止接收。预约 15 分钟付款检查仍使用一期的 Topic、消费组、消息体与 booking_outbox。

任务键由种类、业务 ID 和 UTC 毫秒截止时间组成。在域事务里写入该键和 `deliver_at`，MQ 与 `BookingJobs` 均由领域服务锁后复查。部署的 `app.phase3.send-window-seconds` 需处于 Broker 支持范围。本次将发送窗口设为 3,600 秒，观察到 24 小时和 48 小时的两条任务均保持 PENDING。7 天退款、远期账单和合同结束由 `app.booking.jobs-enabled` 控制的索引扫描处理。默认每 30 秒扫描，每种最多取 100 条；过滤仍有 ACTIVE 意向的已到场预约后再取这一批，避免长期不能退款的记录占用整批名额。

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。测试夹具使用专用账号创建随机库。支付、奖励、退款均为测试账本上的模拟资金。

```powershell
mvn.cmd -f backend/pom.xml '-Dtest=WorkflowDeadlineIT,ContractPersistenceIT,WorkflowPersistenceIT' '-DargLine=-XX:ActiveProcessorCount=4' test
```

一期 HTTP 回归另用开发机实际监听的随机端口访问预约、到场码、成交与账本接口。该轮校验原始 15 分钟截止时间，再在独立库内将两笔验收预约压缩至 12 秒。真实 Broker 投递和重放后，已付状态保持有效，未付预约只关单一次、释放一次到场预算。HTTP 测试通过 1/1，随机 Topic、消费偏移、数据库和临时文件均已清理。本工作区日志为 `.local/phase3-payment-http.log` 与 `.local/phase3-payment-clean.log`。

```powershell
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi -WithHttp
```

24 小时、48 小时和 7 天的等待窗口，通过缩短期限或回拨隔离库对应记录的业务时间覆盖。测试不改动系统时钟或 Broker 配置。[到期消费及并发测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/WorkflowDeadlineIT.java) · [合同与首租资金核对](../backend/src/test/java/com/enjoyrent/wallet/ContractPersistenceIT.java)
