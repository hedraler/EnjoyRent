# 房源布隆过滤器 Redisson 改造与三类缓存问题

现有公开房源的 MySQL 行版本、Redis 条件回填和 Caffeine CAS 继续使用。生产模拟采用两个应用实例、Redis 1 主 2 从、3 个 Sentinel，`quorum = 2`。每个应用实例复用一个 Redisson 客户端，经同一组哨兵访问主节点。`RBloomFilter<Long>` 管理房源 ID，`RLock` 协调跨实例热点重建。单 Redis 原生位图保留为迁移基线。[整体改造方案](project-cache-rocketmq-plan.md) · [原生位图手册](property-id-bloom.md) · [一期验收](phase1-cache-verification.md)

## 房源详情从哪里读

1. 公开请求只传房源 ID。先做正整数和范围校验，再查本机 Caffeine（L1），未命中才查 Redis（L2）。L2 同时校验数据和版本标记。命中则通过 CAS 装入 L1。
2. 两层均未命中，才检查过滤器。只有当前健康代能够确定排除的、已核对区间内的空号才直接返回 404。其余请求按原限流与回源流程查询 MySQL 当前行和内容快照，主库决定是否公开。查到有效数据后先按版本回填 L2，再 CAS 回填 L1。过滤发生在版本标记冷启动 SQL 之前。
3. 房东下架时先提交 MySQL，随后推进 Redis 版本并删除详情，清本机 L1，通过 Pub/Sub 通知其他实例。下架保留布隆成员位。若一个请求读到了 17 版，而 Redis 已推进到 18 版，旧值回填失败，重新读到下架状态后返回 404。布隆判断和重建锁均不参与写操作的版本比较。[现有 Redis 版本校验](../backend/src/main/java/com/enjoyrent/infrastructure/cache/VersionedRedisStore.java) · [Caffeine CAS](../backend/src/main/java/com/enjoyrent/infrastructure/cache/VersionedRegion.java)

## 房源 ID 如何进入 Redisson 过滤器

**每代一个对象。** 每个环境单独设前缀，为房源数据集分配新的代号，例如 `<环境前缀>:{bf:property:v2}:gen:<UUID>`。应用用统一的 Long 编码取得同名 `RBloomFilter<Long>`。候选初值为预计 100,000 个 ID、目标误判率 1%，仅对全新候选执行 `tryInit(100_000L, 0.01)`。记录库实际生成的位数和哈希次数（该规模约 7 次）、编码与布局版本。其他节点的普通读取和补录只打开已经登记的对象。当前代、候选代、构建令牌、已核对上界 `H` 和暂停状态保存在项目自己的控制元数据中。[Redisson Bloom Filter 实现与配置字段](https://github.com/redisson/redisson/blob/redisson-3.52.0/redisson/src/main/java/org/redisson/RedissonBloomFilter.java#L286-L315)

**创建后补录。** 房东创建草稿时，MySQL 创建事务仍须在分配自增 ID 前对 `maintenance_gate` 取得共享锁。事务成功提交后，监听器对健康现役代和有效候选代分别调用 `add(id)`，回滚时跳过。下架、隐藏或删除都保留成员位。补录前记录 epoch 和目标代，结束时复核代号、对象完整性和目标位。若换代、超时或对象损坏，按当前代重试。重复补录或哈希碰撞可能不会产生新增置位；主库创建事实、目标位和代的核对结果才是确认依据。二期按同一语义由事务 Outbox 和 RocketMQ 独立消费组可靠补录。没有健康现役代时，保留待补录事件，或等主库复核发布了覆盖该 ID 的健康代后再确认。[现有事务与提交后监听](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyIdBloom.java) · [二期消费确认](rocketmq-decoupling-plan.md#二期--通用-outbox-与交易通知)

**后台在线推进覆盖范围。** `H` 表示主库中编号不超过它的房源已经逐批核对。创建回调不会单独推进 `H`。后台沿用现有流程，默认每轮结束后间隔 60 秒、每批 256 条。先在主库记下上界 `C = MAX(id)`，再用独立短事务对同一标记行执行 `FOR UPDATE NOWAIT`，遇在途创建就退避。拿到锁即提交释放，再开新的主库一致性快照。首次构建或换代扫描至 `C`，日常只需补 `(H, C]`。各批对目标过滤器执行批量补录并验证目标位。只有全部成功且 epoch、目标代、原代、原上界和相应构建资格仍匹配，才在 Redis 主节点原子发布新上界或切换现役指针。任何一批失败都保留旧上界，新分配的 ID 照常创建和读取。[现有在线核对实现](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyIdBloom.java)

例如 `H=10000`，房源 `10001` 刚上架，但创建消息积压。访问它时，编号超出已核对范围，因此仍可到 MySQL 取得公开详情。之后在线核对把这段实际存在的所有 ID 补齐，才发布更大的 `H`。显式导入旧编号或恢复旧备份时，先将全体实例切为旁路并作废在途构建，再在线建新代。

## 哪些结果可以直接返回 404

| 主节点上的判断 | 业务处理 |
| --- | --- |
| 代未就绪、暂停、已换主待核对、ID 超过 `H`，或读 Redis 出错 | 结果为未知，在回源预算内查询主库 |
| 健康代的 `contains(id)` 返回真 | 结果为可能存在，由主库判断是否真实存在并且允许公开 |
| `contains(id)` 返回假，且下述原子复核确认同一健康现役代、`id ≤ H`、至少一个对应位仍为 0 | 直接返回 404，房源内容 SQL 和版本初始化 SQL 均为零 |
| 复核时换代、发现异常、缺配置或位数组，或无法证明本次判否有效 | 结果为未知，受限回源，记录原因 |

**为什么要复核。** Redisson 经典布隆对象的配置与位数组分开保存。以固定源码版本 3.52.0 为例，`tryInit` 写配置，`contains` 按配置和位数组判断，配置不匹配可能得到假，Redis 对缺失的位也会返回 0。若直接把假翻译成 HTTP 404，单独丢失位数组就可能把真实房源挡掉。[Redisson 成员判断源码](https://github.com/redisson/redisson/blob/redisson-3.52.0/redisson/src/main/java/org/redisson/RedissonBloomFilter.java#L160-L203) · [Redis GETBIT](https://redis.io/docs/latest/commands/getbit/)

**复核的实现边界。** 由一个房源过滤器适配器封装对物理布局的依赖。采用 Redisson 核心库、显式 `LongCodec` 和经典 `getBloomFilter`，基于实际锁定版本建立兼容用例。对全新候选完成 `tryInit` 后，首次初始化脚本核对构建令牌、配置和全新状态，再从位数组字节偏移 `ceil(m / 8)` 起写入该代的固定长度签名，其中 `m` 是 Redisson 的实际有效位数。该操作也为有效位区预留空间。普通 `add` 只触及 `[0,m)`，位数组丢失后再次补位也无法恢复签名。签名只随全新代生成一次，已有代签名丢失时作废并重建。库的 `count()` 估值可能计入尾部签名中的置位。容量依据是主库实际 ID 数，覆盖依据是已完成的核对批次和发布的 `H`。

对待确认的阴性结果，适配器按锁定版本的编码与哈希计算同组偏移，使用主节点上的一段只读 Lua **一次性**校验可信 epoch、代指针、暂停状态、`H`、配置字段、位数组类型、精确长度与代签名，再检查这些成员位。Java 传入十进制 ID，Lua 按无精度损失的方式比较 64 位正整数上界。旧原生位图使用的 `mix64` 布局只用于旧代。开发测试用真实 `add/contains` 和已知 ID 做双向对照，覆盖超过 `2^53` 的 ID。编码、哈希或内部键布局变化时先以新代旁路核对，再开放判否。[固定版本的编码及位偏移算法](https://github.com/redisson/redisson/blob/redisson-3.52.0/redisson/src/main/java/org/redisson/RedissonBloomFilter.java#L83-L157)

## 三类缓存问题的业务措施

| 问题 | 业务链路与生产模拟初值 | 验收观察 |
| --- | --- | --- |
| **雪崩**。不同房源集中到期或哨兵正在切主 | 每次回填独立取随机 TTL。详情 Redis 30～45 秒、Caffeine 5 秒，互动统计 Redis 20～30 秒、Caffeine 2 秒。两个实例错峰预热热门在架房源。正常冷读、版本初始化、预热及 Redis 故障回源共用每实例 2 个并发加载名额。Redis 暂不可用时健康且有效的 L1 可响应，额度耗尽返回 503。发现换主后清 L1、隔离旧回填和旧代，按新业务前缀从主库重建 | 两实例这些加载任务合计最多 4 个，记录 SQL 峰值、付款接口 P99 以及换主前后新上架房源的可读性 |
| **穿透**。批量访问空号或尚未补录的 ID | 先校验主键，再查 L1、L2 和 Redisson 过滤器。只有已覆盖区间内经原子复核的空号才直接 404。其他合法 ID 受限回源。即将查库的公开请求按接口采用 60 秒固定窗口，初值每匿名 IP 60 次、每已登录账号 120 次，来源超限返回 429。随机 ID 共用来源计数，不逐个写负缓存 | 覆盖内确定空号零房源 SQL。超界新房源可返回 200。模拟位数组丢失、误判放行及站内下架，分别核对回源与 HTTP 结果 |
| **击穿**。两个实例同时读取热点房源 42 | 两层未命中、过滤允许回源后，本机先前合并的加载任务按区域与 ID 争 Redisson `RLock`。采用 `tryLock(0, 8, SECONDS)`，持锁者复查 L2，仍缺失才申请名额查 MySQL，版本校验成功后写 L2、CAS 写 L1，由持锁线程释放。等待者每 20～50 毫秒复查 L2，最长等待 200 毫秒并受请求剩余时限约束。超时返回 503。8 秒是显式锁租期 | 两节点同时发起 100 个同热点冷读，健康租期内期望只发生一次内容回源。另让旧请求停顿超过租期并下架房源，验证较旧版本无法覆盖新状态 |

以上限额与租期是生产模拟初值。过期、限流键、Redis 不可用时的本机保护，以及会话恢复另有逐键清单。预约、支付及奖励依靠 MySQL 事务保证业务正确性。[全项目 TTL 与三类故障验收](redis-key-ttl-plan.md#缓存雪崩击穿与穿透) · [缓存问题参考文章](https://blog.csdn.net/m0_63512120/article/details/136151230) · [Redisson RLock](https://redisson.pro/docs/data-and-services/locks-and-synchronizers/)

## 过滤器的寿命、切换与回退

- **构建和回收。** 控制元数据与现役对象持续保留。每个候选使用独立对象名和一条 **30 分钟无有效进展**到期的构建租约。仅已验证的本代扫描进展续期，日常创建补位不会延命。构建先登记再创建对象，租约失效即失去发布资格。发布用原子元数据切换，位数组和配置始终使用自己的代名。成功切换后旧代留 **10 分钟**宽限。巡检按已登记代号再次确认其已退役或废弃、无有效在途任务，再调用整个 Redisson 对象的 `delete()`，失败保留记录重试。配置与位数组均由这套对象生命周期管理。
- **滚动迁移。** 新旧过滤器使用独立命名空间，新对象由主库全量构建。混合版本期间，新实例对新代只记录判断结果，并与主库真实存在性比对。旧代仅在原协议仍完整维护时承担判否。所有写入口接入、在途旧事务结束、新代发布且通过比对后，才统一切换判否。遇到误拦或不明拓扑，立即停止使用新代判否，保持受限回源。旧代只有在核对仍可信时才可重新启用。新代恢复后按代回收旧对象。
- **哨兵恢复。** 切主可能回退一组表面自洽的配置和位数组。判否许可由部署侧维护，绑定已验证的 Redis 主节点身份（进程 `run_id`、哨兵主节点配置代）和本次恢复代。阴性复核须在已经授权的主节点连接上执行，连接重建、请求被重定向或无法确认主节点时先撤销该连接的许可，禁止将原许可自动重试到另一个节点。未取得许可时受限查 MySQL，旧回填与旧构建者按代隔离。全体实例确认新主节点、主库全量在线核对并发布新代后，再开放判否。演练应让客户端先重连、后收到换主通知，这段间隙的请求也须回源。[Redis Sentinel 故障语义](https://redis.io/docs/latest/operate/oss_and_stack/management/sentinel/)
- **验收。** 在真实哨兵、Redis、MySQL 和两个应用实例上分别测三类缓存问题。加测小 ID 晚提交、补录丢失、扫描期间新增、候选租约过期与迟到发布、过滤器配置单独丢失、位数组丢失后被补录重新创建、切代中读到假结果、MQ 重复和积压。旧代或异常代不得凭阴性结果拦截真实房源。记录排除数、旁路原因、主库 SQL、读接口 P95/P99 和尾延迟。既有慢读下架、乱序广播和版本键冷启动测试须继续通过。[原生基线实测](phase1-cache-verification.md) · [双节点缓存验收步骤](redis-key-ttl-plan.md#上线核查与验收)

## 运维入口与迁移次序

| `PROPERTY_BLOOM_MODE` | 在线行为 |
| --- | --- |
| `BYPASS` | 关闭本实例判否、维护和创建补位。已提交事件保留到可确认时重试 |
| `SHADOW` | 哨兵模拟配置初始值。持维护许可的节点从主库建新代。收到公开冷读时用已有的主库结果比对，记录 `shadowCompared`、`shadowFalseNegative` 和 `shadowFalsePositive` |
| `ENFORCE` | 当前主节点许可有效且完整核对后，对同代且覆盖内的阴性执行原子判否 |
| `LEGACY` | 单 Redis 旧协议，适用于此前完整维护的 v1 部署和一期基准测试 |

基础配置在模式和 `enabled` 均未指定时使用 `BYPASS`。单独配置旧开关 `PROPERTY_BLOOM_ENABLED=true` 会选择 v2。重放 v1 基线需显式选 `LEGACY`。跨版本迁移时，先让全体写端采用自增前共享锁，等待历史事务退出。旧部署若继续提供 v1 判否，仍须持续维护它的上界和成员。新实例先设 `SHADOW`，使用共同的业务前缀、主库、哨兵和许可文件。观察已核对范围、实际主键及空号的样本数和误判统计，覆盖内存在行的误拦应为零。再统一切换 `ENFORCE`。Windows 模板选用 `PROPERTY_BLOOM_MODE=SHADOW`，参见[开发模板](../.env.example)和[应用配置](../backend/src/main/resources/application.yml)。

运行时可在任一维护实例启用 `SPRING_JMX_ENABLED=true`，用同一操作系统用户启动的 JDK `jconsole` 连接其本地 Java 进程。打开 MBeans 树中的 `com.enjoyrent.cache → PropertyIdBloom`。属性 `Mode` 和 `Counters` 分别显示当前模式和本实例累计计数。操作 `reconcile()` 立即执行一轮增量或恢复核对，`rebuild()` 在线从主库重建整代，布尔结果表示本轮是否完成。遇到在途分配或其他维护者时，下轮继续。运行一次 `pauseForImport()` 会返回本次导入令牌、作废原上界和候选并让所有共享该数据集的实例旁路。导入结束后 `resumeAfterImport(token)` 解除暂停，再运行 `reconcile()` 构建新代。[维护实现](../backend/src/main/java/com/enjoyrent/catalog/cache/PropertyIdBloom.java)

显式导入旧编号或数据库恢复时，先令所有读端进入 `BYPASS`（或 `SHADOW`），确认旧版在途构建退出。保留共享锁协议，执行本次暂停，完成所有导入事务后恢复并全量核对。若 Redis 可能从旧镜像恢复，先撤销所有实例的原许可，恢复后由部署侧签发新的 `recoveryId`。仅在新代核对完毕后恢复 `ENFORCE`。从 v2 紧急回退可先全体切 `BYPASS` 后排查。若需回到单 Redis 的 v1，应按旧手册先暂停、重建单机数据集再对外启用该模式。

v2 的 `{bf:property:v2}:meta`、`:build-lease` 和 `:retired` 均在部署的业务前缀下。许可切换后第一轮维护会把原现役和候选登记进退役队列，清除指针和 `H`，再从主库建新的 UUID 代。每轮巡检最多读取 16 个到期的代号。巡检排除现役及租约内候选，再按代调用 `RBloomFilter.delete()`，确认该代位数组和配置都已删除才移除登记。默认宽限 10 分钟。可以在宽限后用 JMX 的 `reconcile()` 触发巡检。用 `HGET <业务前缀>{bf:property:v2}:meta active`、`HGET … high`、`ZCARD <业务前缀>{bf:property:v2}:retired` 观察状态。新许可使用相同的布隆控制前缀，详情与统计的 L2 随恢复代使用新前缀。

v1 的三个键独立保留到回退窗口结束。所有 v1 进程、在途请求和维护任务均退出后，将 `$v1Host`、`$v1Port`、`$v1Database` 和 `$v1Root` 设为原单机实例的确切端点、库号和业务前缀。第一条 Redis 命令使用旧协议的原子 `pause` 作废原上界并清理 live/stage，第二条只清除由同一令牌暂停的 meta。命令在仓库根目录运行，示例使用原生默认布局。

```powershell
$v1Root = 'enjoy-rent:biz:v1:{bf:property}'
$v1Keys = @("${v1Root}:meta", "${v1Root}:live", "${v1Root}:stage")
$v1Connection = @('-h', $v1Host, '-p', $v1Port, '-n', $v1Database)
$ticket = [guid]::NewGuid().ToString()
redis-cli @v1Connection --eval backend/src/main/resources/cache/id-bloom.lua @v1Keys ',' pause mix64-v1:119816:7 119816 $ticket
$removePaused = "if redis.call('HGET',KEYS[1],'paused')=='1' and redis.call('HGET',KEYS[1],'epoch')==ARGV[1] then return redis.call('DEL',KEYS[1]) end return 0"
redis-cli @v1Connection EVAL $removePaused 1 $v1Keys[0] $ticket
```

## Redisson 专项实测

2026-12-02 使用 Java 21、Redisson 3.52.0 连接当时的独立测试主机验证以下两组场景，共 6 项通过，0 失败、0 错误、0 跳过。每组使用随机数据库及独立随机键前缀。

- **单节点直连复测。** 当时的 MySQL 端口为 `13306`、Redis 端口为 `16379`。适配器五项全部通过，0 失败、0 错误、0 跳过，耗时 25.78 秒。测试向适配器注入绑定真实 Redis 主进程 run_id 的许可，执行实际 Lua、Redisson 读写及数据库事务。首次运行因第二个 MySQL 物理连接的建立超过测试连接池的 3 秒等待期而中止。复测在开始并发时序前等到两个空闲连接就绪。记录确认测试库已删除。[适配器验收](../backend/src/test/java/com/enjoyrent/infrastructure/cache/RedissonPropertyBloomIT.java)
- **隔离三哨兵的 HTTP 与 JMX 复测。** 应用连接当时测试主机上监听 `39164/39165/39166` 的三个哨兵，并使用共享部署许可的用例副本。Lettuce 与 Redisson 经身份验证访问主节点，数据端口为 `39161`，MySQL 端口为 `13306`。HTTP 与 JMX 一项通过，耗时 30.15 秒。下表后三项为当时该组验收的数据。该用例在主进程持续在线时更换本次许可的恢复代，检查旧代退出和新代重建。附加的历史同机三哨兵运行耗时 31.75 秒，结果相同。[HTTP 与 JMX 用例](../backend/src/test/java/com/enjoyrent/infrastructure/cache/RedissonBloomHttpIT.java)

| 条件 | 结果 |
| --- | --- |
| 默认容量 100,000、1%，含 64 位主键 | 实际 958,505 位、7 次哈希。验证了 `H=9007199254740995` 两侧及 `Long.MAX_VALUE`，原生写入与适配器位验证一致。判否途中切代返回未知 |
| 小 ID 晚提交；重建扫描中创建 | 已发布 `H=1`。事务先分配 2，3 先提交；维护遇到一次 NOWAIT 冲突。2 提交后重建扫描中成功创建 4，本轮发布 3，下一轮发布 4 |
| 候选与回收 | 调低候选键剩余租期后，创建补录、重复扫描同一批均未续期。新增有效扫描进展将租期恢复至 30 分钟。故障注入使租约失效，迟到发布返回 false。推进登记到期时间后两枚物理键均被清理 |
| v1 迁移与回退窗口 | 在随机前缀建原生 `H=42` 和 Redisson `H=48`。同一 ID 48 在原生代为超界，在 v2 可能存在。按旧协议暂停并清理 v1 的 live/stage 后，v2 仍保持 `H=48`，房源 42 的成员资格正常 |
| 覆盖内阴性及真实碰撞 | 使用 10 个预期成员、50% 概率的小尺寸布局。空号 41 经 HTTP 返回 404、房源 SELECT 0 次。空号 40 真实碰撞，经主库返回 404、房源 SELECT 1 次 |
| 丢失位数组后普通补录重新生成部分位；仅丢配置 | 20 与 30 均从 HTTP 得到正确的 200，每次房源 SELECT 2 次。损坏期间创建事件复核失败，重建后成员恢复 |
| 恢复代轮换及维护入口 | 实际 JMX 调用成功暂停、按令牌恢复、核对和全量重建。许可更换后空号先通过主库返回 404/1 条房源 SELECT。新代发布后同号 404/0 条，退休代的配置和位数组均已收回。该用例缩短宽限至 250 毫秒 |

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。下方两组命令还包括相关用例，统计时请按测试类核对，不与上方历史数字直接相加。

- `Test-RedisCache.ps1` 在专用测试 Redis 上执行 `RedissonPropertyBloomIT` 等用例。缓存键按本次随机前缀隔离。
- `Test-RedisFailover.ps1 -WithJava` 为 `RedissonBloomHttpIT` 创建临时三哨兵及独立许可，并在后续故障用例完成后清理。本机部署不需要手动传入口令或节点地址。详细过程见[哨兵演练手册](cache-sentinel-sim.md)。

```powershell
.\infra\scripts\Test-RedisCache.ps1
.\infra\scripts\Test-RedisFailover.ps1 -WithJava
```
