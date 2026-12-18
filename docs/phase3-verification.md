# 三期互动通知、首页推荐与交易到期验收

2026-12-03。验收应用运行在 Windows/JDK 21，中间件当时部署在另一台开发主机。HTTP 双节点各自监听独立端口，使用独立的 Spring 容器、Caffeine、Redis 客户端和 MQ 客户端，位于同一测试 JVM。每组测试使用随机 MySQL 库和专用 Redis 前缀，Broker 测试使用随机主题和消费组。二期哨兵切主与回源基线见[房源缓存二期验收](property-cache-v2-verification.md)。

联合回归发现 **180 项，179 项通过，0 失败、0 错误、1 跳过**。跳过的 `LocalFileStorageTest.rejectsSymbolicLinkTargets` 需要 Windows 测试进程的符号链接权限。交易领域扩大回归 66/66；二期房源布隆、慢读版本回填和回源保护专项 21/21。不同命令的用例有重叠，各组单独计数。本地联合日志为 `.local/phase3-joint-final.log`。

## 安装与启用

以下说明对应当时的版本升级。当前 Windows 开发环境由启动脚本检查和初始化数据库及主题，安装依据见[数据库初始化与恢复指南](数据库初始化与恢复指南.md)。

| 顺序 | 对象 | 安装内容 |
| --- | --- | --- |
| 1 | 已有二期库 | 确认已有 `domain_event_outbox`、`maintenance_gate` 及房源统计版本表。 |
| 2 | 三期事件及排行 | 执行一次 [Outbox 升级](../infra/sql/migrate_phase3_outbox.sql)，增加投递渠道、绝对投递时间和待发索引，建立排行构建标记及追平清单。二期房源创建记录继续由原投递器处理。 |
| 3 | 帖子 | 执行一次 [帖子升级](../infra/sql/migrate_phase3_posts.sql)，增加排行版本、合作到期索引和帖子 ID 分配锁。插入触发器覆盖直接批量导入。 |
| 4 | 互动通知 | 老库缺少 `social_notification.source_event_id` 时执行一次[通知来源迁移](../infra/sql/migrate_social_notification_source.sql)。当前完整建库脚本已含该列及唯一键，旧通知保留空来源。 |
| 5 | 到期扫描 | 执行[交易补查索引迁移](../infra/sql/migrate_workflow_due_indexes.sql)，支持按到场时间查待退预约、按到期时间查未提醒账单。 |

预建 NORMAL 主题 `enjoy-rent-social-events`、`enjoy-rent-post-events` 和 DELAY 主题 `enjoy-rent-workflow-due`。可通过 `SOCIAL_EVENTS_TOPIC`、`POST_EVENTS_TOPIC`、`WORKFLOW_DUE_TOPIC` 指定环境专属名称。完成迁移并将所有写入者部署到新版本后，设置 `PHASE3_ENABLED=true`。现有预约付款主题和消费组继续沿用原配置。部署方按实际 Broker 的 `timerMaxDelaySec` 设置 `WORKFLOW_TIMER_WINDOW_SECONDS`，默认提前投递窗口为 86,400 秒。更远的期限留在 MySQL，待进入窗口再提交 Broker。

互动按 `app.phase3.social.actions` 中的动作切流。启用某动作后，由该动作的 Outbox 消费组落通知。通知组、统计失效组、排行组、帖子补录组和交易到期组各自配置启停。多实例须使用一致的动作清单，同一用途在所有实例使用同一消费组。应用在源事务登记事件，提交后按事件键唤醒投递，定期分批重试待发项。消费者按消息引用从主库读取已提交的事实。[公共 Outbox](../backend/src/main/java/com/enjoyrent/infrastructure/messaging/DomainOutbox.java) · [投递及恢复](../backend/src/main/java/com/enjoyrent/infrastructure/messaging/DomainDelivery.java)

| 改动入口 | 实现文件 |
| --- | --- |
| 房源互动、关注与两组消费 | [PropertyPostService](../backend/src/main/java/com/enjoyrent/catalog/post/PropertyPostService.java)、[SocialService](../backend/src/main/java/com/enjoyrent/support/social/SocialService.java)、[SocialSubscriptions](../backend/src/main/java/com/enjoyrent/support/social/SocialSubscriptions.java)、[BusinessCache](../backend/src/main/java/com/enjoyrent/infrastructure/cache/BusinessCache.java) |
| 帖子创建、互动与资格变化 | [CommunityPostService](../backend/src/main/java/com/enjoyrent/promotion/service/CommunityPostService.java)、[PostCommentService](../backend/src/main/java/com/enjoyrent/promotion/service/PostCommentService.java)、[SupportService 收藏入口](../backend/src/main/java/com/enjoyrent/support/SupportService.java)、[PostRankEvents](../backend/src/main/java/com/enjoyrent/promotion/ranking/PostRankEvents.java)、[合作到期](../backend/src/main/java/com/enjoyrent/promotion/ranking/PostCooperationExpiry.java) |
| 帖子详情和首页 | [PostIdBloom](../backend/src/main/java/com/enjoyrent/promotion/ranking/PostIdBloom.java)、[在线核对](../backend/src/main/java/com/enjoyrent/infrastructure/cache/IdBloomReconciler.java)、[DiscoveryService](../backend/src/main/java/com/enjoyrent/promotion/service/DiscoveryService.java)、[HomeFeed](../backend/src/main/java/com/enjoyrent/promotion/ranking/HomeFeed.java)、[HomeRankStore](../backend/src/main/java/com/enjoyrent/promotion/ranking/HomeRankStore.java) |
| 交易到期和补查 | [期限登记与消费](../backend/src/main/java/com/enjoyrent/booking/mq/WorkflowDeadlineDelivery.java)、[BookingJobs](../backend/src/main/java/com/enjoyrent/booking/job/BookingJobs.java)、[LeaseService](../backend/src/main/java/com/enjoyrent/booking/service/LeaseService.java)、[RewardService](../backend/src/main/java/com/enjoyrent/booking/service/RewardService.java)、[RentService](../backend/src/main/java/com/enjoyrent/booking/service/RentService.java) |

帖子 ID 过滤器使用独立的 `{bf:post:v2}` 数据集。生产模拟沿用二期三哨兵及部署许可，只有当前许可对应的健康代可以直接判空。暂停补录时，超出上界的新帖走受限主库读取。若离线导入必须显式写入已经核对范围内的历史 ID，先用 `PostIdBloom.pauseForImport` 暂停判空，再恢复并核对；日常自增创建保持开放。[读取及维护入口](../backend/src/main/java/com/enjoyrent/promotion/ranking/PostIdBloom.java) · [哨兵部署与许可](cache-sentinel-sim.md)

## 房源互动与关注

| 链路 | 观测 |
| --- | --- |
| 1 点赞、收藏及撤销 | 通知组暂停时收件箱为 0 条，Redis 统计版本与两个节点的 Caffeine 均推进至 1，两端 HTTP 均读到点赞数 1。注入 Outbox 写失败后关系和统计版本一同回滚。 |
| 2 评论与回复 | 请求 UUID 重试只产生一个事实。验证了回复房东、回复自己及双收件人，房东与被回复作者去重并排除操作者；跨房源回复被拒绝。 |
| 3 删除与下架 | 同一条评论重复删除只扣一次统计。历史通知按当前状态显示已删除或不可访问，下架房源没有暴露原正文和首图。 |
| 4 关注、取关、再关注 | 取关保留先前通知，再关注产生新的事件。Broker 重投后首次已读时间不变。该轮共登记 14 个互动事件并生成 12 条通知，全部通知均有关联来源。 |

[互动通知实测与兼容回归](social-notifications.md) · [双实例收件箱测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/SocialEventsHttpIT.java)

## 社区帖子、排行与首页

无关键词的 `GET /api/posts` 缓存排名前 60 个 ID，写后 5 秒到期。请求按排名分批复核资格，返回的单元、月租和当前用户已读状态来自主库。Redis 榜不可读时，按最新合格帖分页回退，每实例同时最多两个回退请求，每秒最多接纳 60 个。关键词搜索和找房筛选使用各自原有查询。

排行在一次主库 SELECT 中取版本、资格和绝对权重。Redis 分值使用 `log₂(w) + 创建小时数 / 72`，与按当前时刻计算 `w × 2^(-帖龄小时/72)` 的次序相同。移出 ZSET 时保留版本。重建在源事务的共享锁下登记变更帖子，构建者按主库批量扫描，再追平变更，在最终排他锁下确认清单为空后切代。候选对象按有效进展续期 30 分钟，退役版本和分值均保留 10 分钟。应用后台检测榜单丢失，也可用 `com.enjoyrent.cache:type=HomeRank` 的 `rebuild` 操作重建。[主库投影](../backend/src/main/java/com/enjoyrent/promotion/ranking/HomeRankQuery.java) · [榜单原子操作](../backend/src/main/resources/cache/home-rank.lua) · [重建](../backend/src/main/java/com/enjoyrent/promotion/ranking/HomeRankRebuilder.java)

| 隔离环境实测 | 观测 |
| --- | --- |
| 暂停帖子补录，保留排行组 | 上界为 9。创作者经 HTTP 报价，房东接受，再发布推广帖 10。B 节点冷读为 200，首页出现该帖并显示对应单元月租 180,000 分，此时现役布隆位仍未补齐。恢复独立补录组后，现役代检测到成员 10。 |
| 本人浏览状态 | 同一候选在登录用户请求中已读，在匿名请求中未读。 |
| 下架及迟到消息 | 推广帖点赞后排行为版本 2；房东下架关联房源，缓存命中时首页立即过滤卡片。重放旧创建事件后 ZSET 仍无该帖，版本 Hash 保留 3。 |
| 榜数据丢失 | 人为删除现役分值键，从未缓存首页的节点取得最新合格普通帖 11。随后重建成功，旧代 TTL 为 595～600 秒，新现役代常驻。 |
| 重建中出现互动 | 暂停构建者已读版本 1 的查询。另一节点写入同一作者两条评论，收藏接口重复调用两次。主库产生一个待追平的帖子，切代后版本为 4，权重为 6，追平清单为零。 |
| 候选补齐 | 缓存头部 60 项后将头部全部设为隐藏。请求 6 张卡，实际从后续候选取回 6 张，顺序正确。 |
| 候选丢失与旧代回收 | 读取候选键的 30 分钟 TTL，再缩短测试键期限使候选失效。旧任务写入及发布均被拒绝。单独删除现役指针后重建，借助主库记录的上一代，旧版本键与分值键都获得 10 分钟 TTL。现役键类型或成员损坏也会回退。[Redis 生命周期专项](../backend/src/test/java/com/enjoyrent/promotion/ranking/HomeRankStoreIT.java) |

验收用部署许可夹具绑定了独立 Redis 当前主进程的真实 `run_id`，Lua、Redisson、MySQL、Broker 和 HTTP 均实际执行。此处覆盖积压、重投、数据缺失及在线重建。[双节点测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/Phase3FeedHttpIT.java)

另从帖子写入口验证了待定、撤销和过期合作均返回 409。排行版本从 1 递增至 9，重复请求不跳号。一赞、同一作者的两条有效评论、一收藏得分权重为 7。注入 Outbox 失败后帖子回滚，形成的空号 1 在已核对范围内返回 404，帖子 SQL 为 0。隐藏帖 2 的成员位保留。直接 INSERT 时 3 号晚提交、4 号先提交，核对推迟，最终两帖均可读。另将构建者暂停在第一页扫描中，此时通过 HTTP 新发 5 号帖，发布及冷读均为 200。该轮按原上界发布 4，下一轮推进至 5 并验证新代成员位。[写链路和过滤器回归](../backend/src/test/java/com/enjoyrent/infrastructure/cache/Phase3PostWritesHttpIT.java)

## 交易到期

| 链路 | 事务条件与实测 |
| --- | --- |
| 11 预约付款 | 正常接受预约落 15 分钟付款截止。缩短隔离预约期限后，真实延时消息关闭未付预约，再次投递仍只有一次预算释放。已付预约只有一笔 5,000 分预约款。 |
| 12 成交意向 | 正常创建落 24 小时截止及绝对时间任务，提前检查返回待重试。进入争议状态后，原期限任务被确认并保留争议状态。DRAFT 到期后重复检查，关联合同为 EXPIRED、待付账单均为 CANCELLED。 |
| 13 奖励 | 核验 WAITING 的 48 小时窗口、争议冻结及复核后重新计算的 48 小时。旧期限重投无法提前结算。压缩夹具期限后，真实 Broker 投递与补查竞争只结算一次，奖励净额和费用各记一笔。 |
| 14 七天退款 | 让七天到场退款和签约首租付款同时开始。专项中退款先完成，预约款账本中 REFUND 与 RENT_CREDIT 合计恰好一行、金额 5,000 分，首租抵扣为 0，实际支付 100,000 分。 |
| 15 租金提醒 | 到期未付账单重复提醒时只登记一次，沿交易通知路径通知，租客账单仍待主动支付。 |
| 16 合同自然结束 | 依 Asia/Shanghai 的业务日期核对 ACTIVE 合同，重复结束后合同与意向均为 ENDED，对应单元释放，已付及未付账单保留。 |

当时的 Broker 实际 `timerMaxDelaySec=259200`（72 小时）。将测试投递窗口配置为 1 小时后，正常生成的 24/48 小时任务均保留 PENDING。到期领域测试使用真实 MySQL、钱包和 MQ；预约另从实际 HTTP 入口回归。短时夹具验证真实投递，长周期用数据库到期时间构造边界。[交易专项验收与命令](phase3-workflow-verification.md) · [到期与投递回归](../backend/src/test/java/com/enjoyrent/infrastructure/cache/WorkflowDeadlineIT.java) · [退款、抵租及合同回归](../backend/src/test/java/com/enjoyrent/wallet/ContractPersistenceIT.java)

## 同一笔业务的双节点联调

首次认证、上架、创作者审批、报价、发帖、租客点击、预约、付款、下架使用同一随机库和同一批账号。为复用真实文件引用校验，测试在独立库准备四份虚构的 READY 文件记录和一个审核员角色。业务状态通过 HTTP 接口推进。暂停与恢复订阅通过重新打开 B 节点的应用上下文完成，A 节点持续服务。[完整测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/Phase3JourneyHttpIT.java)

| 身份申请 | 首套住房申请 | 房源 | 出租单元 | 合作 | 推广帖 | 租客触达 | 预约 | 接受预约事件 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 1 | 1 | 1 | 1 | 2 | 1 | 1 | 5 |

1. 房东只通过一项审核时没有 OWNER，双通过后才可创建房源。两个节点读取同一草稿均为 404，上架后均为 200，公开响应未包含详细地址及产权材料引用。
2. 帖子补录组暂停期间，B 冷读推广帖成功，排行组已将其加入首页。租客浏览首页后触达数为零，主动点卡才建立触达 1。预约的来源快照绑定了该触达、帖子、合作和出租单元。
3. 预约通知组暂停时，房东接受、租客支付 5,000 分。恢复后只产生一封接受通知，读信后重发原事件保持 `read_at` 不变。两次付款到期检查后预约仍为 PAID，预算预留和预约款支付各一笔。恢复的帖子补录组也确认了原创建事件。
4. B 暂停在已取得旧内容但尚未回填的位置。A 下架并推进房源版本至 4。放行后的慢请求及 A、B 两次新请求均返回 404，Redis 无旧内容。推广帖从首页及 ZSET 移除并保留排行版本 2。已付预约的来源快照未变，金额为 5,000 分。

## 复现

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。默认端口使用本机回环地址。隔离库由专用测试账号创建和回收。

```powershell
$it = @('-f','backend/pom.xml','-DargLine=-XX:ActiveProcessorCount=4')
mvn @it '-Dtest=Phase3FeedHttpIT' test
mvn @it '-Dtest=Phase3JourneyHttpIT' test
mvn @it '-Dtest=SocialEventsHttpIT,PropertyPostPersistenceIT' test
mvn @it '-Dtest=Phase3PostWritesHttpIT,HomeRankStoreIT' test
mvn @it '-Dtest=WorkflowDeadlineIT,ContractPersistenceIT' test
mvn.cmd -f backend/pom.xml test
```

联合回归可将上述 `-Dtest` 改为 `*Test,Phase3FeedHttpIT,HomeRankStoreIT,SocialEventsHttpIT,Phase3PostWritesHttpIT,WorkflowDeadlineIT,ContractPersistenceIT`。当时的隔离回归使用独立主机上的单节点 Redis，涉及布隆判空的 HTTP 用例提供与主进程匹配的测试许可。这轮隔离回归未演练跨宿主机故障、三期切主时的消费积压恢复或生产规模的持续负载。回收范围为本轮测试库、键前缀、专用测试主题和消费组。

## 共享开发环境上线

2026-12-03（Asia/Shanghai），三期在共享开发库 `enjoy_rent` 上启用。JDK 21 执行 `mvn -o -f backend/pom.xml -DskipTests package` 成功。IDEA 的 `EnjoyRentApplication` 运行配置读取仓库根目录 `.env`，使用 `sentinel-sim` 和 `PHASE3_ENABLED=true`。上线后，在 Windows 的 `127.0.0.1:8088` 核实该配置对应的新 Java 进程，MySQL、Redis 和 RocketMQ 均在另一台主机运行。此处为当时的配置和数据快照。当前本机启动使用 `demo` 和新签发的 Sentinel 主节点许可。

| 核验项 | 共享环境实测 |
| --- | --- |
| MySQL | 上文四份迁移均已执行。7 张受影响表的原有列按主键逐行核对一致，保留 22 篇帖子、14 条合作、6 笔预约和 6 张账单。迁移前的结构与数据备份已用当前 Windows 用户解密校验，位于 `.local/phase3-dev-backup-20261202T174903Z.sql.dpapi`。 |
| Redis | 3 个 Sentinel 一致报告主节点端口 `17379`，2 个副本，部署许可与主节点匹配。房源过滤器沿用 `SHADOW`。帖子过滤器核对上界为 22，主库 22 个帖子 ID 各核对 7 个位点，154 次均命中。 |
| 首页推荐 | 已发布榜包含 13 篇推广帖和 8 篇普通帖。21 篇的资格与分值、全部 22 篇的排行版本逐项匹配主库。Redis 现役指针、分值与版本均为常驻键，指针与主库发布代一致，待追平记录为 0。 |
| RocketMQ | 新建互动、帖子、交易到期 3 个持久主题，每个 4 读 / 4 写队列。6 个业务主题路由全部可读写。该应用实例的 5 个三期消费组和 3 个既有消费组均已连接，订阅标签与代码一致。Broker 最长延时为 72 小时，应用提前投递窗口为 24 小时。 |
| HTTP | 基础设施健康端点返回 200，DB、Redis 均为 `UP`。首页总数 21，首屏前三个 ID 为 `18,17,12`。读取首帖 18 返回 200 且 ID 一致。搜“房”返回 200、总数 20，找房返回 200、总数 13。超出上界的 ID `2147483647` 返回 404。 |

共享库中的帖子 ID 从 1 至 22 连续，覆盖内空号的 404 与零帖子 SQL 见上文隔离回归。共享环境使用现有数据做只读业务验收，支付、退款及重复投递使用隔离回归的结果。

启动当前开发环境后可在 PowerShell 复查。以下操作要求存在可查看的帖子，数量和首页顺序随业务数据变化。

```powershell
$base = 'http://127.0.0.1:8088'
(Invoke-RestMethod "$base/actuator/health/infra").components
$homePage = (Invoke-RestMethod "$base/api/posts?page=1&size=3").data
$homePage | Select-Object total, page, size
$postId = $homePage.items[0].id
(Invoke-RestMethod "$base/api/posts/$postId").data | Select-Object id
(Invoke-RestMethod "$base/api/discovery/posts?page=1&size=3").data | Select-Object total
```
