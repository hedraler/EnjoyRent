# 一期房源缓存、过滤器和预约消息验收

2026-12-02 在隔离环境运行。Windows 上使用 JDK 21，MySQL、Redis 和 RocketMQ 当时运行在独立开发主机。两个 HTTP 节点分别启动 Spring 应用上下文和随机端口，使用独立 Caffeine、Redis 客户端和失效订阅，位于同一 JVM，共用一次性 MySQL 库。测试前缀按轮次随机生成。本文中的房源、账号和预约都是夹具。

## 业务结果

公开房源和统计通过 [BusinessCache](../backend/src/main/java/com/enjoyrent/infrastructure/cache/BusinessCache.java) 注册的两个版本化加载器读取。公开投影来自 [PropertyPublicLoader](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyPublicLoader.java)，主表行版本用于回填，内容版本用于定位快照。[PropertyService](../backend/src/main/java/com/enjoyrent/catalog/service/PropertyService.java) 在写事务提交后触发失效。[PropertyPostService](../backend/src/main/java/com/enjoyrent/catalog/post/PropertyPostService.java) 和 [统计存储](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyStatsStore.java) 在实际互动变更的同一事务递增独立统计版本。

基础设施分别实现 [Redis 原子操作和 WATCH 会话](../backend/src/main/java/com/enjoyrent/infrastructure/cache/VersionedRedisStore.java)、[Caffeine 条件替换及故障回源](../backend/src/main/java/com/enjoyrent/infrastructure/cache/VersionedRegion.java)、[失效订阅](../backend/src/main/java/com/enjoyrent/infrastructure/cache/CacheInvalidationSubscription.java)。[房源 ID 核对任务](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyIdBloom.java) 在主库锁外扫描并使用 [位图 Lua](../backend/src/main/resources/cache/id-bloom.lua) 发布上界。

| 链路 | 验收对象 | 观测结果 |
| --- | --- | --- |
| 1 公开详情 | 仅提交房源 ID 的匿名 HTTP GET | A 冷读后，B 首读命中 Redis、第二次命中本机 Caffeine。B 两次读取合计 0 条 SQL，第二次增加 0 条业务 Redis 命令。真实 Redis 值中没有详细地址、产权文件 ID、审核历史。历史省份缺失时响应空串。 |
| 2 编辑与上下架 | 公开详情、版本标记、两个节点的 L1 | 对房源 10 挂起已读完 MySQL 的 HTTP 请求，对房源 20 挂起已命中 Redis 的请求。A 下架并推进至 18 后放行，两个被挂起的请求均返回 404，Redis 只保留版本 18。房源 42 重新上架至 19 后，两端依次收到过期的 18 和用于确认投递顺序的后续消息，仍返回 19。编辑、审核、上下架与原管理入口另有数据库及 HTTP 回归。 |
| 2 房源 ID 过滤器 | 自增 ID 分配、在线重建、真实位图碰撞与故障 | 小编号 10001 晚提交并漏补位，10002 先提交。扫描中第三个房东成功创建并上架 10003；第二批补录失败后上界留在 10000。重启后仍能冷读新上架房源，复核成功才发布 10003。首次构建和整代重建也分别覆盖扫描期间继续创建。[专项记录](property-id-bloom.md) |
| 3～5 互动 | 两个账号、独立计数版本、事务回滚和慢查询 | 两端共享点赞、收藏、有效评论总数，本人标志按访问者查询。写响应在当前事务读取最新结果，重复操作保留原版本。暂停的旧统计读恢复后得到新总数，Redis Hash 的版本和计数与主库一致。一次事务先收藏再评论，回滚后两项变更、版本、缓存均恢复至事务前状态。回复、越权删除、重复删除以及缺字段 Hash 重建都有断言。[持久化用例](../backend/src/test/java/com/enjoyrent/catalog/post/PropertyPostPersistenceIT.java) |
| 6～7 预约 MQ | 原接受、付款、通知、重投与关单入口 | 通知组积压 1 → 0，恢复启动后 1,673 ms 收件。重复消息保留一封和原已读时间。已付预约保持 PAID 且只有一笔 5,000 分支付，未付预约只实际关单一次并释放 2,000 分一次。[事件号、时钟与资源清理](rocketmq-phase1-verification.md#2026-12-02-缓存一期联调回归) |

Redis 专项还主动断开了测试节点自己的 WATCH 会话和订阅连接。失去 WATCH 的旧初始化未覆盖新标记；漏收广播的节点重连后清空本地条目。同 key 的 24 个冷读共享一次取源。读模式为 DIRECT 的写节点也能使其他两级缓存节点失效。[版本竞争用例](../backend/src/test/java/com/enjoyrent/infrastructure/cache/VersionedCacheRedisIT.java)

## 计时和负载口径

- 详情 42 的写事务通过 JDBC `commit()` 成功返回记录提交时点，用同一 JVM 的单调时钟对齐。两条观察线程每约 1 ms 检查节点版本下界。客户端收到下架 HTTP 200 后并发向 A、B 发 GET，记录各自首次 404 完整响应的耗时和此前收到的旧 200 数。此耗时包括线程调度、一次 HTTP 往返及必要的主库读取。
- 四组负载使用同一份库、同一请求序列、4 个客户端工作线程。每组单独启用新的 HTTP 上下文和 Redis 前缀，先预热 64 次，再测 256 次。其中 128 次访问公开详情，64 次访问匿名互动，64 次访问已覆盖段内空号。热点房源为 10、20、30、42。每次匿名互动包含一次公开详情读、一次统计读及一次房东公开资料查询，每组共调用 320 次业务缓存。
- SQL 统计应用发出的 JDBC 语句执行次数，排除连接池探活、提交和测试夹具。Redis 统计业务客户端逻辑命令，Lua 调用记一次，WATCH 冷启动的各条命令分别计入，布隆判定另加一次。连接握手、脚本首次装载、Pub/Sub 建连和认证流量不在该计数内。L1、L2 命中率各用本层命中数除以实际读次数，同键并发合并和重试会改变分母。
- P95/P99 以每次从发送 HTTP 到收完响应体的墙钟耗时排序，取向上取整的分位位置。此轮只测小型热点集、固定并发和私网，JIT、桌面调度、网络和短 TTL 均会影响尾延迟。

## 本轮实测数字

最终复测中，JDBC 提交返回至客户端收到 HTTP 200 耗时 19.399 ms，A、B 首次观察到版本下界 18 分别在提交后 10.158 和 25.631 ms。从客户端收到 200 起算，两端首次收到 404 分别为 **34.601 ms、37.383 ms**，两次探测均首次即返回 404。前一轮相同探测为 42.406 ms、43.296 ms。B 的失效可能晚于写接口响应。若节点漏收 Pub/Sub，热条目可能在重连清理或 TTL 到期前继续可见。

| 读模式 | SQL 总数 / 每请求 | 业务 Redis 命令 / 每请求 | L1 命中 / 读取 | L2 命中 / 读取 | P95 | P99 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| MySQL 直读 | 384 / 1.50 | 0 / 0 | — | — | 38.545 ms | 46.043 ms |
| 仅 Redis | 128 / 0.50 | 460 / 1.80 | — | 204/268（76.1%） | 40.289 ms | 51.204 ms |
| Caffeine + Redis，过滤关 | 125 / 0.49 | 244 / 0.95 | 256/320（80%） | 0/61（0%） | 39.388 ms | 43.641 ms |
| Caffeine + Redis，过滤开 | 64 / 0.25 | 128 / 0.50 | 256/320（80%） | 0/64（0%） | 10.793 ms | 18.137 ms |

两级缓存组的 L2 未命中均来自空号。过滤关闭时，并发合并后有 61 次旁路；开启时 64 次直接排除，成员判定平均耗时 3.239 ms。开启后剩下的 64 条 SQL 全部读取房东公开资料。同样设置的前一轮，两级过滤关的 P95/P99 为 41.789/51.520 ms，过滤开为 9.882/16.392 ms。此负载只有 4 个热点与 25% 覆盖段空号，不能据此推算生产容量。

另用两个全冷的 HTTP 节点核对过滤边界。开启端先建到 `H=42`，直接与主库核对区间内全部 42 个 ID。4 个真实编号均放行，38 个空号的实测误判率为 0/38；小容量专项另行构造并验证了真实碰撞。随后下架 30，在持有共享锁的导入事务中生成新的自增房源及其单元、快照，保留原上界，两个节点依次读取相同的 ID。

| 冷读类别 | 请求数 / HTTP 结果 | 过滤关 SQL / Redis | 过滤开 SQL / Redis | 开启后的判定 |
| --- | --- | ---: | ---: | --- |
| 已上架且已覆盖 | 3 / 200 | 6 / 27 | 6 / 33 | 3 次均取到正确房源 |
| 覆盖段空号 | 38 / 404 | 38 / 152 | 0 / 76 | 38 次直接排除 |
| 刚提交且超过 H | 1 / 200 | 2 / 9 | 2 / 11 | 版本初始化及取内容均旁路 |
| 远超 H 的空号 | 2 / 404 | 2 / 8 | 2 / 10 | 2 次旁路，各用 1 条主库 SQL |
| 已下架且已覆盖 | 1 / 404 | 2 / 9 | 2 / 11 | 位图放行，主库判定下架 |

## 复核命令

本轮按不同测试用例去重共 **76 项通过，0 失败、0 错误、0 跳过**。其中缓存、房源生命周期和互动整合回归 69 项，双节点 HTTP 和四组负载 1 项，故障回源版本保护 3 项，预约 Broker 和真实 HTTP 业务回归 3 项。最后再次运行的 7 项 Redis 竞争用例与 HTTP 负载已在上述数字中。MQ 脚本的资源准备和清理检查另计。最终故障回归覆盖降级读期间下架、源版本落后、终次回源时原条目被替换；持续冲突达到上限时返回 503。

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。默认回环端口为 MySQL 13306、独立 Redis 16379、NameServer 9876 和 Broker 10911。各条 Maven 命令依次运行，共用同一份编译输出。

```powershell
mvn.cmd -f backend/pom.xml '-Dtest=BusinessCacheTest,PublicCacheRepairTest,BusinessCacheRedisIT,VersionedCacheRedisIT,PropertyIdBloomIT,PropertyPostPersistenceIT,PropertyPostWebTest,OwnerCatalogPersistenceIT,OwnerCatalogWebTest,OwnerCatalogLiveIT' test
mvn.cmd -f backend/pom.xml '-Dtest=PropertyCacheHttpIT' test
mvn.cmd -f backend/pom.xml '-Dtest=VersionedCacheFallbackTest,VersionedCacheRedisIT,PropertyCacheHttpIT' test
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi
.\infra\scripts\Test-BookingMqPhase1.ps1 -UseBrokerApi -WithHttp
```

安装与升级顺序见[运行手册](runbook.md#房源缓存上线)。本次仅在随机隔离库执行建表与迁移，在当时独立开发主机的随机 Topic、消费组和 Redis 前缀上测试，业务库迁移留给部署。布隆判否默认关闭，等所有自增写者升级且旧事务结束后开启。消息验收核对了正常业务规则产生 15 分钟截止时间，实际等待 Broker 投递的两套用例在隔离库缩短至 8 秒和 12 秒。当时的测试专用付款时钟与独立开发主机校准。部署仍使用系统 UTC。

