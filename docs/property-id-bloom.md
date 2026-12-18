# 房源 ID 布隆过滤器上线与复核

本文记录单 Redis 环境的 **LEGACY 原生 Redis 位图**。以下参数、键名和运维命令均对应这套迁移基线。哨兵环境使用分代 Redisson `RBloomFilter<Long>`，在独立命名空间从 MySQL 在线重建。[Redisson 上线、回退及隔离验收](property-bloom-redisson-plan.md#运维入口与迁移次序)

公开房源详情的两级缓存都未命中时，过滤器用一次 Redis Lua 调用核验位图并检查成员资格。只有位图完整、`id ≤ H` 且至少一位为 0 时，公开详情才直接返回 404。草稿、下架和已删除房源都可以留在位图中。过滤器判断为“可能存在”时，由主库决定公开状态。

## 上线顺序

1. 在当前主库先执行 [标记表迁移](../infra/sql/migrate_property_id_gate.sql)。重复执行安全。新库初始化脚本也包含这张 InnoDB 表和 `rental_property` 主键行。
2. 部署新版创建服务，等待所有旧版写事务结束。当前仓库的生产创建入口是 `PropertyService.create`。它在房源 `INSERT` 之前按主键执行 `SELECT … FOR SHARE`，直到包含首份快照的事务结束才释放锁。提交后的事件幂等补位，回滚没有补位事件。
3. 同一部署的所有实例使用相同主库、Redis、`app.business-cache.redis-prefix` 和位图参数，环境间使用独立 Redis 前缀。确认所有写端均遵守共享锁约定后，单节点迁移基线显式设置 `PROPERTY_BLOOM_MODE=LEGACY`。全体旁路时使用 `BYPASS`。首次启用后，任务发布首代之前也会回源。

| Spring 配置项（前缀 `app.cache.property-bloom`） | 默认值 | 作用 |
| --- | ---: | --- |
| `mode` | 单机基线显式设 `LEGACY` | 使用原生协议判定、提交后补位及后台维护 |
| `maintenance-enabled` | `true` | 使用独立线程定期核对。允许多个实例维护同一代 |
| `interval-ms` | `60000` | 一轮完成或遇锁退避后，距离下次尝试的时间 |
| `batch-size` | `256` | 每批扫描的最大行数，可设 1 至 1024 |
| `bitmap-bytes` | `119816` | 每代位图容量，另有 36 字节代号头部。重建期间可同时存在两代 |
| `hashes` | `7` | 每个正整数 ID 的哈希位置数 |

默认容量按约 10 万个 ID、约 1% 理论误判率估算。元数据记录布局和已核对上界。每次读写均校验代号、位图头和完整长度。扩容时可将所有维护节点统一切换至新布局再启用维护，布局不匹配的读节点会旁路，新布局首次核对会从头重建。线上评估可读取 `PropertyIdBloom.metrics()` 的判定调用数、排除数、可能存在数、各原因旁路数、锁冲突数及本轮观察到的上界滞后。`membershipNanos` 统计启用后判定调用的客户端耗时，包括哈希偏移计算、Redis 往返和结果解析。

## 在线核对

后台固定起始代和原上界，再从主库读取 `C = MAX(id)`。单独的短事务只执行一次 `FOR UPDATE NOWAIT`。MySQL 返回 3572 时，本轮退出。取得锁时立即提交，然后在新开的主库一致性快照中按主键分批扫描、补位。首次和整代重建扫描至 `C`，增量只扫描 `(H,C]`。写入任何一批失败都不会推进 `H`。发布脚本再次比较 epoch、原代、原 `H` 和目标位图签名，匹配后才推进 `H` 或原子切换整代。定时维护下一轮会重新扫描尚未确认的范围。

## 批量导入与恢复

仓库中没有单独的生产房源批量导入器。通过 SQL 或其他程序批量申请自增 ID 时，每个写事务都要先执行下面的锁查询，再在同一事务、同一连接内分配 ID 并完成插入。共享锁会随提交或回滚释放。提交后可以对本批 ID 补位，核对任务会补上漏写。

```sql
START TRANSACTION;
SELECT resource_name FROM maintenance_gate
WHERE resource_name = 'rental_property' FOR SHARE;
-- 确认返回 rental_property 后在本事务内执行房源和快照 INSERT。
COMMIT;
```

**导入显式旧编号时**，先开启写事务并取得上述共享锁，再让整个环境进入旁路、作废在途扫描。跨多个写事务导入时，可另开一个数据库事务，从旁路前到最后一批提交后一直持有该行共享锁，防止 Redis 暂停标记丢失后核对任务在批次间发布上界。下列 PowerShell 示例从仓库根目录执行，`redis-cli` 的连接、认证及 DB 编号应指向本部署的 Redis。把前缀与布局替换为部署配置，并保存本次 UUID。

```powershell
$keys = @('enjoy-rent:biz:v1:{bf:property}:meta', 'enjoy-rent:biz:v1:{bf:property}:live', 'enjoy-rent:biz:v1:{bf:property}:stage')
$script = 'backend/src/main/resources/cache/id-bloom.lua'
$epoch = [guid]::NewGuid().ToString()
redis-cli --eval $script @keys ',' pause mix64-v1:119816:7 119816 $epoch
```

收到 `OK` 后再提交写入，仍须在每个写事务内持有上述共享锁。`BUSY` 表示另一轮导入正在占用旁路。所有批次都已提交或回滚、其他导入程序也已退出后，用同一令牌恢复。

```powershell
redis-cli --eval $script @keys ',' resume mix64-v1:119816:7 119816 $epoch
```

`resume` 返回 `OK` 后，定时任务会在线构建新代，发布前读请求继续回源。主库恢复、Redis 从旧备份恢复等可能回退 ID 或元数据的操作，应在维护窗口先对**所有实例**关闭判定及维护，待恢复完成后针对恢复后的 Redis 作废旧代，再重新启用。这样恢复过程中丢失的 Redis 旁路标识也不会使任一节点使用旧上界。

## 隔离集成验收

下表保留 2026-12-02 的隔离验收结果。当前复查请先按[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，连接 Docker Desktop 发布的 MySQL `13306` 和测试 Redis `16379`。夹具创建随机数据库和每例独立的 Redis 前缀，结束后清理。两个节点使用独立 Redis 连接，房东创建、审核、上架和公开详情调用业务服务，锁竞争使用独立数据库事务。故障注入仅作用于指定的 Redis 操作。[验收代码](../backend/src/test/java/com/enjoyrent/catalog/PropertyIdBloomIT.java)

```powershell
mvn.cmd -f backend/pom.xml '-Dtest=PropertyIdBloomIT' test
```

2026-12-02 实测 4 项全部通过，0 失败、0 错误、0 跳过。测试类耗时 26.09 秒。日志确认随机数据库已删除。

| 场景 | 隔离环境结果 |
| --- | --- |
| 小 ID 晚提交、漏补位 | `H=10000`。`10001` 保持未提交时，`10002` 先提交。维护任务收到 NOWAIT 冲突，`H` 保持 10000。`10001` 提交后的置位故意失败 |
| 扫描、第二批写失败和恢复 | 扫描暂停时第三位房东创建并上架 `10003`，另一节点冷读得到该房源。第二批失败后 `H=10000`。重建维护对象后原 ID 冷读成功，漏补位的 `10001` 此时上架也可冷读。重试后 `H=10003`，三个实际 ID 均可能存在 |
| 首次构建、整代重建 | 首次扫描至 `10005` 期间成功创建 `10006`。重建扫描至 `10006` 期间成功创建 `10007`。两次发布的上界都等于本轮最初的候选上界 |
| 真实哈希碰撞及健康检查 | 在 8 字节、1 哈希的测试布局下，空号 `61` 直接 404，版本 SQL 和内容 SQL 均为 0。空号 `62` 发生真实哈希碰撞并由主库判为 404。另验证位图丢失、错代、整代切换、旧任务迟发布、互斥导入令牌及事务回滚 |
