# 房源缓存二期验收

2026-12-02。公开详情继续使用 `GET /api/properties/{id}`。详情与互动统计共用每实例两个回源名额。部署侧许可绑定 Redis 主进程、Sentinel 配置代和恢复编号。房源创建事务可同时写入 Outbox，由独立 RocketMQ 消费组补录当前过滤器及有效候选代。当时在独立主机上验收哨兵配置，Redis 服务端版本为 7.4.12，Java 客户端使用 Redisson 3.52.0 和 Lettuce。[缓存与代管理](property-bloom-redisson-plan.md) · [逐键期限及热点测试](redis-key-ttl-plan.md)

## 房源冷读和异常

| 实测条件 | 结果 |
| --- | --- |
| 两个 HTTP 应用实例，共享独立主机上的 MySQL 与 Redis，100 个同热点冷读 | 100 个 HTTP 200，房源内容 SELECT 1 次，版本初始化 SELECT 1 次。哨兵拓扑冷启动另见下文 |
| 两实例并发加载不同房源与互动统计 | 合计峰值 4，每实例 2；额外两个请求均为 HTTP 503 |
| 下架后分别从两实例发起请求 | 写成功至首个 404 分别为 18.395 ms、19.260 ms，观测到的旧 200 均为 0 |
| 原持锁者停顿超过 8 秒，期间下架 | 旧读未覆盖版本 20，后继持有者的锁仍在；等待者收到 503，含 HTTP 开销的往返用时 223.5 ms |
| 单独 Java 进程持锁后退出 | Redis 上剩余租期 7,620 ms；到期前返回 503，到期后返回 200 |
| 按来源跨节点读取超界 ID | 匿名每接口每分钟 60 次、登录账号 120 次；超限后返回 429 |
| MySQL 小 ID 晚提交，构建期间第三笔创建成功 | H 从 1 推进至 3，再推进至 4。遇在途写者时 NOWAIT 退避 1 次。丢失配置、位数组或候选租约时不会错误发布覆盖范围 |

两个 HTTP 节点各有 Spring 应用上下文、端口、Caffeine、Redis 客户端和订阅，测试运行在同一个 JVM。退出持锁者的场景另启一个 JVM。以上历史回归使用随机 MySQL 库和 Redis 键前缀。单 Redis 专项和三哨兵换主演练分别统计。[回源保护测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/PublicCacheGuardsIT.java) · [分代过滤器测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/RedissonPropertyBloomIT.java)

哨兵专项初次运行时，100 个同热点请求全部在等待锁的预算内超时，房源 SELECT 为 0。重复启动三轮都返回 100 个 200。独立探针测得两个全新 Redisson 客户端首次加锁分别耗时 146.987 ms、224.016 ms，同一客户端的后续加锁为 2.932～6.581 ms。应用现在在哨兵模式的就绪阶段，使用同一客户端和一次性随机键预先执行取锁与释放。该步骤最多占用 1.5 秒，业务请求的 200 ms 等待预算保持不变。

修复后再次分别新建两组应用实例，**每轮 100/100 个请求返回 200，每轮内容与版本 SELECT 各 1 次**，每轮成功持锁 1 次。两个应用合计观察到的锁等待超时、迟到持锁和 Redis 故障回源均为 0。同一哨兵拓扑下，两次压力测试均观测到每实例 2 个加载同时执行，额外的两个请求返回 503。验收时间跨至 2026-12-03。[就绪阶段实现](../backend/src/main/java/com/enjoyrent/infrastructure/cache/PublicCacheGuards.java) · [完整保护参数和复现方式](redis-key-ttl-plan.md)

瘦 Spring 容器中的普通 `BusinessCache` 调用方继续使用原构造方式，正式应用的版本化区域装配限流与主节点许可。此前因依赖注入报错的普通缓存测试 10 项、原生过滤器测试 4 项均已在重新编译后通过。12 月 3 日的最终 Maven 联合回归覆盖默认 `*Test`（含 `PublicCacheStartupTest` 两项）和 `PropertyEventSentinelHttpIT`。共 156 项，155 项通过，失败和错误均为 0，构建成功。唯一跳过的是 `LocalFileStorageTest.rejectsSymbolicLinkTargets`，原因是 Windows 测试进程没有创建符号链接的权限。其余显式执行的双节点和故障专项单独计数。工作区联合回归日志为 `.local/property-v2-final-suite.log`。

## 相同房源请求下的模拟付款

Windows 上运行 JDK 21 应用，直连当时独立主机的 MySQL 13306 和 Redis 16379。每组先执行 8 笔预热付款，然后计时 100 笔独立预约的首次模拟付款。每笔付款同时发起两路房源读，每路顺序请求两个固定 ID，每组共 400 次详情请求，其中 300 次命中已上架房源、100 次查询超界空号。两组选用相同顺序和并发数，逐笔核对付款结果，另用 SQL 核对每组 100 条、每条 5,000 分的付款流水。

| 房源读模式 | 房源 SELECT | 业务 Redis 逻辑命令 | L1 命中/查找 | L2 命中/查找 | 详情 P95/P99 | 付款 P95/P99 |
| --- | ---: | ---: | ---: | ---: | --- | --- |
| 主库直读 | 400 | 0 | 0/0 | 0/0 | 15.262 / 19.556 ms | 64.801 / 76.146 ms |
| Caffeine + Redis | 100 | 403 | 297/400 | 3/103 | 30.362 / 46.998 ms | 75.952 / 106.725 ms |

本次两级缓存减少了 75% 的房源查询，付款 P99 比直读组高 30.579 ms。该对照是单次、固定次序的开发环境样本。过滤器与来源限流在此性能用例中关闭，空号走版本初始化。Redis 数字取自业务缓存命令计数器，不含认证、哨兵、Pub/Sub 和底层协议流量。故障切换与候选发布的结论来自单独的用例。[付款混压测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/PropertyPaymentLoadIT.java)

再用同一主机的稳定哨兵集群重复上述请求序列。在计时的第 25 次付款时并发下架 30 号房源，第 75 次付款时重新上架；每次写后均从公开 HTTP 入口核对状态。两个模式各写入 100 条 50 元付款流水，两次上下架都成功。

| 哨兵模式下的房源读取 | 房源 SELECT | 业务 Redis 逻辑命令 | L1 命中/查找 | L2 命中/查找 | 详情 P95/P99 | 付款 P95/P99 |
| --- | ---: | ---: | ---: | ---: | --- | --- |
| 主库直读 | 400 | 0 | 0/0 | 0/0 | 30.948 / 36.087 ms | 80.039 / 91.368 ms |
| Caffeine + Redis | 100 | 503 | 297/400 | 3/103 | 36.238 / 42.760 ms | 59.222 / 66.195 ms |

这一轮两级缓存的付款 P99 比直读组低 25.173 ms，详情 P99 高 6.673 ms。两组各 100 笔付款，P99 取从小到大排序后的第 99 笔。两次环境对照的尾延迟变化方向不同，容量规划还需在目标工作集和持续负载下重复测量。

### 本机复查单节点与哨兵负载

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。下列命令针对默认端口。先核对单节点付款负载和布隆适配器，结果与前文历史样本分别记录。

```powershell
mvn.cmd -f backend/pom.xml '-Dtest=PropertyPaymentLoadIT' '-DargLine=-XX:ActiveProcessorCount=4' test
mvn.cmd -f backend/pom.xml '-Dtest=RedissonPropertyBloomIT' test
```

需要重测三哨兵下的热点冷读和并发上下架时，在单独的 PowerShell 窗口运行整个代码块。它使用本轮独立的随机口令、许可和临时容器，不会操作开发集群的选主和许可。该临时集群关闭 AOF，测量值应与持久化开发拓扑分开记录。

```powershell
. .\infra\scripts\Common.ps1
Use-DevJava
$python = Get-DevPython
$tool = Join-Path $DevRoot 'infra/scripts/Test-SentinelTopology.py'
$state = Join-Path $DevState ("sentinel-load-" + [Guid]::NewGuid().ToString('N') + '.json')
$priorTestPassword = $env:REDIS_SIM_PASSWORD
$priorDataPassword = $env:SPRING_DATA_REDIS_PASSWORD
$priorSentinelPassword = $env:SPRING_DATA_REDIS_SENTINEL_PASSWORD
$env:REDIS_SIM_PASSWORD = [Guid]::NewGuid().ToString('N')
try {
    & $python $tool start --docker-image redis:7.4 --state $state
    if ($LASTEXITCODE) { throw '临时集群启动失败' }
    & $python $tool replicated --state $state
    if ($LASTEXITCODE) { throw '临时集群复制检查失败' }
    $inventory = Get-Content -LiteralPath $state -Raw -Encoding UTF8 | ConvertFrom-Json
    $nodes = ($inventory.sentinels | ForEach-Object { "127.0.0.1:$_" }) -join ','
    $permit = Join-Path $inventory.root 'permit.properties'
    $env:SPRING_DATA_REDIS_PASSWORD = $env:REDIS_SIM_PASSWORD
    $env:SPRING_DATA_REDIS_SENTINEL_PASSWORD = $env:REDIS_SIM_PASSWORD
    $it = @('-f','backend/pom.xml','-Dspring.data.redis.sentinel.master=enjoy-cache',
        "-Dspring.data.redis.sentinel.nodes=$nodes","-Dapp.cache.topology.manifest=$permit",
        '-DargLine=-Xmx768m -XX:ActiveProcessorCount=4')
    mvn.cmd @it '-Dtest=PublicCacheGuardsIT#coldHotReadsCapacityRateAndLease' '-Dtest.guards.sentinel=true' test
    if ($LASTEXITCODE) { throw '热点冷读测试失败' }
    mvn.cmd @it '-Dtest=PropertyPaymentLoadIT' '-Dtest.payment.publication=true' test
    if ($LASTEXITCODE) { throw '并发上下架测试失败' }
} finally {
    try {
        if (Test-Path -LiteralPath $state) {
            & $python $tool stop --state $state
            if ($LASTEXITCODE) { throw '临时集群清理失败，请核对本轮状态文件' }
        }
    } finally {
        $env:SPRING_DATA_REDIS_PASSWORD = $priorDataPassword
        $env:SPRING_DATA_REDIS_SENTINEL_PASSWORD = $priorSentinelPassword
        $env:REDIS_SIM_PASSWORD = $priorTestPassword
    }
}
```

## 房源创建事件

在随机库使用真实创建接口。注入 Outbox INSERT 错误后，房源和已认证住房的绑定一同回滚。禁用写节点的即时投递并丢弃该次本机补录，创建重试成功并提交一行 PENDING。已核对上界为 42，刚上架的 44 号详情返回 200。读节点启动后恢复 PENDING 并发送，第一次消费缺少可信许可，未确认处理。许可恢复后 Broker 第二次投递成功，再按稳定事件键主动重放成功，主库仍只有一条事件。修改事件时间的消息也被消费端拒绝。覆盖内空号 41 返回 404，房源 SQL 为 0。当时复测的 MySQL、RocketMQ 和 Redis 7.4 三哨兵集群均位于同一台独立主机，随机 Topic 路由和消费组偏移清理后为零。[HTTP 与 MQ 实测](../backend/src/test/java/com/enjoyrent/infrastructure/cache/PropertyEventSentinelHttpIT.java)

当时版本部署前须核对 [Outbox 建表脚本](../infra/sql/create_domain_event_outbox.sql)，以及一期的房源分配标记和统计版本表。当前本机环境按[数据库初始化与恢复指南](数据库初始化与恢复指南.md)检查。为 `PROPERTY_EVENTS_TOPIC` 准备普通消息主题，消费者组取 `PROPERTY_EVENTS_GROUP`。房源写入端开启 `PROPERTY_EVENTS_ENABLED=true`。应用启动时分批恢复待发事件，管理端可使用 `POST /api/admin/property-outbox/{propertyId}/replay` 定向重放。返回 202 表示工作已入队。发送状态 SENT 和处理日志 PROPERTY_BLOOM_CONFIRMED 分别记录 Broker 确认与布隆补录确认。[事务写入](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyCreatedOutbox.java) · [投递及消费](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyCreatedDelivery.java)

Windows 复查使用 [Test-RedisFailover.ps1](../infra/scripts/Test-RedisFailover.ps1)。脚本先在临时集群运行 `PropertyEventSentinelHttpIT`，然后执行故障用例。各测试结果按用例区分，详细步骤见[哨兵演练手册](cache-sentinel-sim.md)。

```powershell
.\infra\scripts\Test-RedisFailover.ps1 -WithJava
```

## 历史切主实测

故障用例独占另一套六进程集群。退出原主 39167 后，三名 Sentinel 最终一致识别新主 39169，配置代从 0 升至 1。故障脚本在 6.375 秒时首次观测到新配置代，当时 Sentinel 尚未填入新进程标识；之后确认两份应用的 Lettuce 和 Redisson 客户端均连到同一个新主。旧缓存内容和已撤销会话的拷贝已预置在新主上。

| 两个 HTTP 节点 | 切主后、尚无新许可 | 许可恢复后 |
| --- | --- | --- |
| 已下架的 42 号房源 | 404 | 404 |
| 刚上架的 43 号房源 | 200 | 200 |
| 已撤销的旧登录 | 503 | 401 |

重新登录后跨节点返回 200。新代完成主库核对前，空号 41 回源；发布后，另一节点可直接排除。故障用例 1/1 通过。当时的模拟覆盖单台主机内的数据进程故障，实际部署拓扑的六容器持久卷配置另做静态检查。临时集群关闭了 AOF，报告中的等待时间和吞吐量未覆盖持久化写盘、跨机器故障和持续晚高峰负载。[切主步骤与日志口径](cache-sentinel-sim.md)

## 测试环境清理

12 月 3 日，当时两组测试结束后，开发机核验两套集群的主进程身份、Sentinel 身份和本轮标记，向测试主机上的启动程序发送清理信号。随后从开发机逐个连接测试主机的 `39161–39172` 端口，12 个专用端口均明确拒绝连接（Windows TCP 10061）。同次检查中，共享 MySQL（13306）和 Redis（16379）均接受 TCP 连接。两份 Windows 客户端临时许可及本轮临时 Maven POM 已清理。Outbox 建表脚本在随机验收库执行，共享业务库未执行本轮迁移。
