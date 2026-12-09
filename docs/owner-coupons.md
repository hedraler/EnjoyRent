# 房东优惠券秒杀

房东在 `/owner/coupons` 创建草稿、编辑、发布或提前停止。租客在公开房源详情领取，在「我的 → 我的优惠券」查看本人持券。首期租金在订单或业务通知的付款确认页选券，原合同列表也会引导租客核对首期账单。

## 金额和资格

- 发行人取登录房东账号。房东管理接口逐次检查 OWNER 角色和活动归属。同一自然人拥有不同房东账号时，券仍只适用于发行账号名下的线上合同。
- 领券时间为左闭右开区间。每名租客每活动限领一张，仅本人可使用。提前停止只关闭新的领取，已发的券继续按领取时固定的规则使用。未使用的券在用券截止时刻过期。领取不会预约或占用房源。
- 首期模拟付款按原账单金额判断满减门槛。先抵扣可用预约款，再抵扣所选券，每张账单最多用一张。券面额高于剩余金额时，只核销实际抵扣额。预约款已覆盖全额时，券保留在券包。
- 所选券、付款租客、合同收款房东、账单期次、是否已用及有效期都在服务端复核。券失效或实际金额与页面确认不同，返回 409，请租客重新核对。
- 已付款记录满足 `amountFen = paidFen + creditFen + couponDiscountFen`。本次实际验收的首期原额为 3,000 元，预约款抵扣 50 元，优惠券抵扣 200 元，实付 2,750 元。

## 发券与恢复

1. 发布先在 MySQL 把草稿改为 `PREPARING` 并冻结规则。预热 Redis 库存、租客映射、元数据和 Stream 消费组后，把 MySQL 状态提交为 `OPEN`，最后打开 Redis 入口。中途失败可以重新点击发布。每个活动的 Redis 键共享哈希槽。
2. Lua 优先返回租客原有的 claimId。首次受理用 Redis 服务端时间校验窗口和库存，在一次脚本内登记租客、扣库存、写 Stream。任务包含 claimId、活动 ID、租客 ID、冻结版本和受理时间。此时 HTTP 返回 `PROCESSING`。
3. 消费者用 `XREADGROUP` 读新任务，用 `XAUTOCLAIM` 接管超时未确认任务。在一个 MySQL 事务中锁活动行、核验租客、按受理时间检查活动、条件扣减真实库存、保存租客券和成功结果。claimId 与活动内租客的唯一键共同防重。
4. **MySQL 事务提交即发券成功。随后成功分支只执行 XACK。** 如果已提交而来不及确认，重投按原领取记录处理。暂时错误保留待确认任务，确定拒绝先保存终态，再按原 claimId 幂等返还应返的预扣并确认消息。
5. 核销发生在另一笔付款事务中。付款凭据、账单状态、预约款抵扣、券的使用时间和原有合同生效逻辑一并提交。优惠券没有 Outbox、RocketMQ 事件、转发器或通知消费者。预约和付款原有的其他业务事件沿用原流程。

Redis 中的剩余数表示此刻还能受理多少次。房东页面的剩余数来自 MySQL，表示尚未发出的券数。在途的领取会产生短暂差值。券包和付款只读取已经提交的券。

**库存异常处理**　库存、元数据、租客映射或消费组缺失，或库存与校验值不一致时，入口暂停。房东可点「核对库存」。后端在活动行锁内暂停受理，核对保留的完整 Stream、终态领取记录、券号及 MySQL 余量。可重新开放的库存等于 MySQL 剩余量减去尚未入库的受理数。重新投递旧消息仍使用原 claimId。若 Stream 已丢失或无法证明完整性，入口保持关闭，不按初始总量补库存。

## 主要接口

所有业务金额均为整数分。时间字段使用带时区的 ISO 8601 格式。

| 方法和路径 | 用途 |
| --- | --- |
| `GET /api/owner/coupon-campaigns?page=1&size=12` | 当前房东的活动、总量、剩余、已领、已用、已过期张数 |
| `POST /api/owner/coupon-campaigns`，`PUT /api/owner/coupon-campaigns/{id}` | 保存草稿。字段为 `name`、`thresholdFen`、`discountFen`、`total`、`claimStart`、`claimEnd`、`useUntil`，编辑还需 `version` |
| `POST /api/owner/coupon-campaigns/{id}/publish`、`/stop`、`/reconcile` | 发布、停止或核对本人活动 |
| `GET /api/properties/{id}/coupons` | 查看已审核公开房源的房东活动。已登录时附本人领取状态 |
| `POST /api/coupon-campaigns/{id}/claims` | 当前租客申请领取。已受理返回原 claimId 和 `PROCESSING`，库存不足或时间不符返回对应状态 |
| `GET /api/coupon-campaigns/{id}/claims/{claimId}` | 本人的待处理或最终结果，成功后含 couponId |
| `GET /api/me/coupons?status=AVAILABLE&page=1&size=12` | 券包支持 `ALL`、`AVAILABLE`、`USED`、`EXPIRED` |
| `GET /api/me/rent-bills/{id}/coupons` | 当前付款租客的首期账单候选，按面额和到期时间排序 |
| `POST /api/demo/rent-bills/{id}/pay` | 沿用模拟付款接口。选券时提交 `requestId`、`couponId` 和 `expectedPaidFen`，页面同时提交 `expectedDepositCredit`。旧的无券请求继续兼容 |

## 数据库与部署

- 新库使用[完整建库脚本](../infra/sql/enjoy_rent_schema.sql)。分模块初始化时，[合同与租金脚本](../infra/sql/create_contract_rent_tables.sql)也包含相同的优惠券结构。
- 存量库先执行[一次性增量迁移](../infra/sql/migrate_owner_coupons.sql)，再部署使用新列的后端。脚本保留原有付款的主键、金额、时间、唯一键及禁止更新删除的触发器。新增 `coupon_id` 默认为 NULL，`coupon_discount_fen` 默认为零。本项目原版账务检查的数据库名称为 `rent_payment_chk_2`。如部署方另行命名过约束，先用 `SHOW CREATE TABLE rent_payment` 核对对应金额表达式。
- 同一部署的实例共用 `COUPON_REDIS_PREFIX`，每个环境分别设置。消费默认开启，`COUPON_WORKER_ENABLED=false` 可暂停消费。默认轮询间隔为 400 毫秒，超时接管为 30 秒，分别可用 `COUPON_POLL_DELAY_MS`、`COUPON_RECLAIM_IDLE_MS` 设置。消费者暂停期间，已受理的请求保持处理中。
- 不给在用的优惠券键设置 TTL，也不要裁剪仍用于核对的 Stream。需要记录 Redis 的持久化、备份和故障转移策略。MySQL 提交前的受理凭据在 Redis 内，整套 Redis 恢复到旧快照时可能丢失尚未落库的请求。单靠 MySQL 无法重建这些请求。

## 验收记录

功能验收使用随机隔离 MySQL 8.4.13 数据库、独立 Redis 前缀和临时本机 HTTP 端口。全部金额均为模拟付款，测试数据未写入共享开发业务库。

验收后，「数据库开发对话」已在共享开发库 `enjoy_rent` 执行一次 [存量迁移](../infra/sql/migrate_owner_coupons.sql)。4 条 DDL 均成功，3 张新券表核验时均为 0 行。付款表的券字段、唯一索引、外键和金额校验均已生效。唯一一笔历史付款迁移前后均为应付 1,830 元、预约款抵扣 50 元、实付 1,780 元，新增的 `coupon_id` 为 NULL，`coupon_discount_fen` 为 0。原有字段与禁止更新、删除的触发器定义均未改变。

| 检查 | 实测结果 |
| --- | --- |
| 新库与旧库 | 完整建库和分模块建库通过。原版付款表升级后，两笔旧付款的金额、编号、时间与迁移前一致，券抵扣都为零。既有不可变触发器仍拒绝修改 |
| 争抢与重试 | 同时放行 1,000 个有租客角色的服务层请求，争抢 100 张券。100 次受理、900 次已抢完，最终有 100 名不同持券人，数据库剩余和消费组待确认数均为零。另测单租客并发重复点击 |
| 故障恢复 | 真实 Redis 测试覆盖提交后尚未 XACK 的重投、库存及映射缺失、完整 Stream 丢失后保持关闭、确定拒绝幂等返还和暂时数据库故障。截止前受理的任务在截止或提前停止后仍可完成 |
| 付款事务 | 跨房东、跨持券人、过期、低于门槛、非首期与实付不符均被拒绝。同一张券并发支付两张首期账单，仅一笔成功。面额封顶及预约款全额抵扣均通过。主动回滚已完成的首付事务后，券仍未用，租金账单恢复待付，预约款仍为已付且未抵扣 |
| 真实浏览器 | Edge 的 1440×960 和 390×844 两个尺寸各自用独立账号完成创建、编辑、发布、领取、网络重试、查券、提前停止和选券付款。已付后券包显示已用，房东已用计数为 1。应用没有创建 RocketMQ 客户端 |
| 搜索范围 | 用户端和管理端所有 Vue 源码的搜索控件检查通过，唯一入口仍是首页。浏览器另检查新增页面和付款页面没有关键词框 |

[桌面付款截图](owner-coupons-desktop.png) · [窄屏付款截图](owner-coupons-mobile.png)

后端常规测试合并本次相关集成测试，共 189 项，188 项通过，1 项因当前 Windows 测试进程无法创建符号链接而跳过。单独复跑的 30 项发券、迁移、账务及真实浏览器集成检查全部通过。最后补充原券号与付款回滚断言后，针对发券和付款再次运行 7 项，全部通过。用户端和管理端构建通过。用户端 28 项 Vitest 与 11 项通知、付款和首页搜索浏览器回归全部通过。

### 改动位置

| 范围 | 文件 |
| --- | --- |
| 领券和房东管理 | `backend/src/main/java/com/enjoyrent/coupon/` 下的 `CouponController`、`CouponCampaigns`、`TenantCoupons`、`CouponStream`、`CouponWorker`、`CouponIssuer` 和 `Coupons`。脚本在 `backend/src/main/resources/coupon/{gate,reclaim}.lua`。配置在 `application.yml`，公开房源领券列表的路径在 `SecurityConfig.java` |
| 付款 | `booking/service/RentService.java`、`booking/service/ContractService.java`、`booking/dto/ContractContracts.java`。接口示例已更新到 [api-shared-examples.md](api-shared-examples.md) |
| 数据库 | `infra/sql/enjoy_rent_schema.sql`、`infra/sql/create_contract_rent_tables.sql`、`infra/sql/migrate_owner_coupons.sql` |
| 房东工作台、房源与券包 | 用户端的 `OwnerCouponsPage.vue`、`MyCouponsPage.vue`、`PropertyCoupons.vue`、`PropertyPage.vue`、`router.ts`、`WorkspacePage.vue`、`DiscoverySidebar.vue`、`OutlineIcon.vue`、`coupons.ts`、`coupons.css` 和 `unit-detail.css` |
| 付款页面 | `contracts.ts`、`use-bill-coupons.ts`、`BillCouponChoice.vue`、`OrdersLeases.vue`、`LeaseFlow.vue`、`LeaseSchedule.vue`、`orders-leases.css`、`ContractsPage.vue` 和 `NoticeRecordPage.vue` |
| 验收 | `CouponIssuanceIT.java`、`CouponMigrationIT.java`、`legacy-rent-payment.sql`、`ContractPersistenceIT.java`、`OrdersDesktopLiveIT.java`、`CouponBrowserScenario.java`、`coupons-live.mjs` 和 `business-notices.spec.ts` |

### 可复验入口

- 后端的 [CouponIssuanceIT](../backend/src/test/java/com/enjoyrent/coupon/CouponIssuanceIT.java)、[CouponMigrationIT](../backend/src/test/java/com/enjoyrent/coupon/CouponMigrationIT.java) 和 [ContractPersistenceIT](../backend/src/test/java/com/enjoyrent/wallet/ContractPersistenceIT.java) 分别覆盖受理发券、旧库升级和账务事务。
- 构建用户端后运行 `OrdersDesktopLiveIT#couponsFromPublicationToFirstRent`。它启动临时后端，并用[浏览器脚本](../frontend-user/e2e/coupons-live.mjs)走真实 HTTP。浏览器测试故意中断一次结果查询，然后点击重试，没有替换业务响应。
- 前端在 `frontend-user` 运行 `npm run build`、`npm test` 及 `npm run test:e2e -- business-notices.spec.ts home-search.spec.ts`。后两套 Playwright 回归使用模拟接口，与上述真实 HTTP 场景分开计数。

### 尚未覆盖的上线条件

共享开发库的迁移已完成，生产体量的 `rent_payment` 迁移锁等待尚未测量。并发样本覆盖单活动 1,000 次服务入口请求，未测跨网络的持续 HTTP 峰值或 Redis 主从切换。核对操作需要读取该活动保留的全部受理记录，活动量大的部署还要评估核对耗时、Stream 容量和历史活动轮询成本。
