# 享租客 Docker 中间件部署与维护

从 Windows 项目根目录用 PowerShell 管理。只操作 Docker Desktop 本机 Linux 管道中的 `enjoy-rent-dev` 项目。保留所有命名卷及旧项目。普通开发优先使用[一键启动](Windows本地开发环境部署指南.md)。

```powershell
.\infra\scripts\Start-Infra.ps1
.\infra\scripts\Init-Database.ps1
.\infra\scripts\Check-Infra.ps1
```

首次建库前只查中间件用 `Check-Infra.ps1 -SkipDatabase`。停止整套项目用 `Stop-Dev.ps1`。只在应用已停止时单独运行 `Stop-Infra.ps1`。

脚本先确认 `desktop-linux` 唯一指向本机 `dockerDesktopLinuxEngine` 命名管道。启动、停止和写入命令都重新核对。Compose 项目名和两份配置文件固定，进程里继承的数据库端口、Redis 参数和口令不会覆盖项目的 `.env`。离线执行 `.\infra\scripts\Test-DockerTargetOffline.ps1` 可验证错误上下文、重定向项目名与旧环境变量不会影响本机服务，测试使用模拟命令。

## 端口与数据位置

所有已发布端口都在 `127.0.0.1`，不依赖宿主机网络模式。Compose 以 `infra/compose.yml` 和 `infra/compose.redis-sentinel.yml` 合并启动，固定项目网络。单独运行其中一份不能得到完整开发环境。下表省略卷名前缀 `enjoy-rent-dev_`。

| 服务 | Windows 端口 | 主要数据位置及用途 |
| --- | --- | --- |
| mysql 8.4 | 13306 | `mysql-data`，容器内 3306，开发、测试和隔离恢复库 |
| redis 7.4 | 16379 | `redis-test-data`，独立测试实例，AOF，不参加选主 |
| cache-a、cache-b、cache-c | 17379、17380、17381 | `data-a`、`data-b`、`data-c` 各自保存数据和可写配置，角色随选举改变 |
| observer-a、observer-b、observer-c | 27379、27380、27381 | `sentinel-a`、`sentinel-b`、`sentinel-c` 各自保存 Sentinel 身份与纪元 |
| namesrv 5.3.4 | 9876 | 提供路由，Broker 以 `namesrv:9876` 注册 |
| broker 5.3.4 | 10911、10909 | `mq-data` 挂到 `/home/rocketmq/store`，含消息、消费位点与配置 |
| dashboard 2.1.0 | 8082 | [管理页面](http://127.0.0.1:8082/)，与 Broker 共享网络命名空间 |

另有两个辅助服务。`cache-network` 维持六个 Redis 进程共享的网络命名空间，进程之间用同一回环地址和不同端口互访。`mq-init` 仅在 Broker 启动前处理本项目卷挂载点的所有权，成功后应显示退出码 0，Broker 仍按非 root 用户运行。11 个常驻业务容器应为 healthy，`cache-network` 应为 running。常驻服务设置 `unless-stopped` 及 Docker local 日志轮换。MySQL 和 MQ 每份日志上限 10 MiB，Sentinel 组每份 5 MiB，最多各保留 3 份。

## 只读检查

```powershell
. .\infra\scripts\Common.ps1
Invoke-DevCompose config --quiet
Invoke-DevCompose ps --all
docker.exe --context desktop-linux volume ls --filter 'label=com.docker.compose.project=enjoy-rent-dev'
Invoke-DevCompose exec -T broker sh mqadmin clusterList -n namesrv:9876
.\infra\scripts\Initialize-Topics.ps1 -CheckOnly
.\infra\scripts\Initialize-Topics.ps1 -TestDatabase -CheckOnly
.\infra\scripts\Check-Infra.ps1 -IncludeApplications -WithTestBackend
```

后两项涉及测试应用，未用 `-WithTestBackend` 初始化时可略去测试主题检查，健康检查也省略 `-WithTestBackend`。`Check-Infra.ps1` 验证监听、回环握手、数据库签名与事务、独立 Redis、三哨兵投票与复制屏障、主题权限和路由。在启用应用检查时，另核对健康组、Vite 代理和在线消费组。请勿把展开后的 Compose 配置、容器环境变量、私有材料或未脱敏日志粘贴到外部服务。

## MySQL

使用 utf8mb4、UTC 和原有 ngram 词元长度 2。容器 root 只通过本机 socket 执行受控脚本，Spring 使用独立业务账号。测试账号针对随机前缀建库。开发和测试口令不能互换。签名、停写升级、加密备份和恢复步骤见[数据库指南](数据库初始化与恢复指南.md)。恢复到随机新库，不会自动切换活动库。

```powershell
.\infra\scripts\Check-Database.ps1
.\infra\scripts\Check-Database.ps1 -TestDatabase
.\infra\scripts\Backup-Database.ps1
.\infra\scripts\Backup-Database.ps1 -TestDatabase
```

## Redis 选主与许可

默认主组名 `enjoy-cache`，每个哨兵均应看到另两个哨兵、两个副本，法定票数 2。Windows 上的 Lettuce 与 Redisson 都通过 3 个本地 Sentinel 获取可达的回环地址。不要把初始 17379 当作永久主端口。默认数据节点内存限制 192 MiB、`noeviction`、密码认证和 AOF。为方便现有卷保留角色与选举信息，不直接覆盖其 `node.conf`。独立 16379 只允许本机测试，不保存开发账号登录态。

`Start-Infra.ps1` 在 Windows 端分别联系三个哨兵，核对端口、角色、主进程身份、配置纪元、法定票数、两个副本同步和带过期时间的写后读取。首次签发 `.local/windows-dev/cache-primary.properties`，重复启动同一主进程时保留许可。若合法重启改变了主进程身份，会在完整核验后重新签发。恢复代变化后原登录应失效。主动撤回许可、许可损坏或选举未收敛，均不能直接复制旧文件恢复。

健康组会分别报告 `db`、`redis` 和 `cachePermit`。最后一项使用当前 JVM 正在用的许可校验器。一个进程曾丢失哨兵多数确认时，即使数据库与 Redis 恢复正常，该进程也可能继续拒绝原许可。这时整体状态为 `DOWN`，HTTP 返回 503。不能以另一个应用或单独的 Redis 探针正常代替当前应用的检查。新版本在首次撤销活动许可时记录原因，不输出恢复编号或连接凭据。

先对照应用日志和下列结果，确认三个哨兵对主节点和纪元的判断一致、两个副本均在线且指向同一主进程。每个哨兵的 `sentinel_tilt` 都应为 0。若哨兵暂时进入 TILT，等其恢复并重新验证法定票数、复制位置与业务写入。脚本签发时不会计入状态缺失、异常或为非零的投票。本机核验要求三个哨兵全部稳定。通过环境变量在容器内认证，输出不包含密码。

```powershell
. .\infra\scripts\Common.ps1
foreach ($node in 'observer-a','observer-b','observer-c') {
    Invoke-DevCompose exec -T $node sh -ec 'export REDISCLI_AUTH="$REDIS_PASSWORD"; redis-cli -p "$NODE_PORT" info sentinel'
    Invoke-DevCompose exec -T $node sh -ec 'export REDISCLI_AUTH="$REDIS_PASSWORD"; redis-cli -p "$NODE_PORT" sentinel master "$REDIS_SENTINEL_MASTER"'
}
foreach ($node in 'cache-a','cache-b','cache-c') {
    Invoke-DevCompose exec -T $node sh -ec 'export REDISCLI_AUTH="$REDIS_PASSWORD"; redis-cli -p "$NODE_PORT" info replication'
}
```

只有已核实拓扑、确认数据一致且需要重新授权时，才使用以下入口。已启动的两个 JVM 能读取新恢复代，无需为此停机。原会话随之失效，请在浏览器重新登录。只有开发端运行时去掉 `-WithTestBackend`。

```powershell
.\infra\scripts\Start-Infra.ps1 -RenewPermit
.\infra\scripts\Check-Infra.ps1 -IncludeApplications -WithTestBackend
```

若应用尚未运行，第一条核验通过后用 `.\infra\scripts\Start-Dev.ps1 -WithTestBackend` 启动应用。常规启动不加 `-RenewPermit`。主节点身份未变、许可仍有效时无需重新签发。不要删除初始化标记、放回旧许可文件或通过重启进程跳过重新授权。

### 热点读取和耐久确认

本地模板设置 `REDIS_AOF_FSYNC=always` 与 `BUSINESS_CACHE_REPLICA_ACK_ENABLED=true`。在本机 Redis 7.4 上测试时，同一批写入与 `WAITAOF` 请求会遇到副本尚未报告最新落盘位置的情况。单改刷盘策略仍可能等待约 1 秒，超过原有 200 毫秒争锁预算。现在对尚未完成的锁操作做一次延迟合并检查，必要时通过短期标记和 `WAIT` 请求副本再次报告进度。锁是否成功仍由原 Redisson 操作裁决。没有延长争锁时间或取消副本确认。参见 [Redis 对 WAITAOF 的语义说明](https://redis.io/docs/latest/commands/waitaof/)。

标记每实例一个、有效期 4 秒。额外写入和每次写盘会带来 I/O 成本。应用默认关闭该选项，生产 profile 即使误配开关也不启用。压测和故障演练见[后端业务验收](后端业务验收.md)。仅使用单机 Docker 不能证明跨主机容灾。

```powershell
.\infra\scripts\Test-RedisCache.ps1 -WithSentinelLock
.\infra\scripts\Test-RedisCache.ps1 -SentinelHttpOnly
.\infra\scripts\Test-RedisCache.ps1 -SentinelPaymentOnly
.\infra\scripts\Test-RedisFailover.ps1 -WithJava
```

第一项使用独立 Redis，并在本机哨兵集群用随机锁名测量首次和后续锁操作。第二项在隔离的逻辑库与随机业务前缀运行双节点 HTTP。第三项在同一套哨兵上比较直查与两级缓存，分别执行 100 次模拟付款、400 次房源读取和两次上下架，核对账本与 SQL。两项 HTTP 专项均使用逻辑库 14、独立业务前缀、只读开发许可和临时 MySQL 库。为了比较耗时，建议单独运行，不要同时构建或压测其他模块。

第四项另建一次性隔离拓扑，模拟主进程退出、选主、许可拒绝、授权、重连和副本恢复。脚本核对项目标签、本轮编号与完整容器 ID 后才回收临时资源。不要在共享开发库随意停主或手改主从角色。

## RocketMQ 与通知链路

开发集群 `EnjoyRentCluster`，Broker `enjoy-rent-broker` 注册 `127.0.0.1:10911`。Dashboard 与 Broker 共用同一网络命名空间，Windows 和 Dashboard 都能访问该注册地址。Broker 关闭自动创建业务主题，定时轮启用。开发和隔离各有 8 个主题，其中付款超时和工作流到期为 DELAY，预约接受、房源、社交、帖子、会话、工作台事件为 NORMAL。每套应用按默认选项有 12 个消费组。完整名称、Tag、重投与故障复验见 [RocketMQ 专项](RocketMQ专项验收.md)。

- Dashboard 的首页可能先于主题配置可读。启动脚本等待实际路由、读写队列、消息类型与 Broker 注册状态。消费组查看使用刷新接口以免把旧缓存当作实时数据。已存在但类型不符的主题会报错停止，先查来源及历史数据。
- 发送成功与业务处理成功需分开核对。排障时同时检查发件箱、对应消费组积压及业务收件记录。不要通过删消息或改偏移消除积压。
- 仅测试消息持久化使用 `Test-RocketMqRestart.ps1`。它短暂中断本项目 Broker 和 Dashboard，保留 NameServer 和卷。当前是单 Broker、异步刷盘，正常重启通过不代表突发断电无数据损失。

## 整组停启复验

先启动 `Start-Dev.ps1 -WithTestBackend`。等待所有在途业务和定时写入结束，不要在演练期间操作页面或并行运行其他验收。以下命令会短时停止本项目所有进程和容器，重启并额外执行一次重复启动。

```powershell
.\infra\scripts\Test-DevRestart.ps1
```

记录写入 `.local/windows-dev/restart-<时间>/`。逐库比对服务器身份、各表结构中的可写列和按主键排序的行内容摘要、附件 SHA-256，并核对九个命名卷、三节点 Redis 和独立 Redis 的短期 AOF 样本。若定时任务或其他用户在窗口内产生合法写入，脚本会指出变化的表，需核对差异后重新选静默窗口，不能通过覆盖数据求通过。

### 12 月 17 日停启实测

本机记录为 `.local/windows-dev/restart-20261217-171246-034/` 以及 `.local/windows-dev/restart-test-2.log`。四个应用端口在停止时释放，Compose 项目无运行中容器，9 个命名卷均保留。再启动时核对了新的主进程身份，三个哨兵一致指向 `127.0.0.1:17379`，两个从节点在线，TILT 为 0，AOF 正常，复核后自动重签许可。旧会话请重新登录。

- `before.json`、`after.json` 和 `application.json` 分别来自停机前、启动后和再次启动后。开发库 213 行、隔离库 3,469 行，各 73 表和 22 份附件。三次内容摘要逐表一致。三个 Redis 组节点与独立测试实例的短期持久化样本三次均通过。另与[停机前备份](数据库初始化与恢复指南.md#12-月-17-日的双库恢复)交叉核验。
- 11 个业务容器恢复健康。Dashboard 可读，两组共 16 个主题和 24 个消费组在线。`bindings-restarted.json` 核对 12 个 Docker 发布端口和 4 个应用端口，均为回环地址。`infra-restarted.log` 中两个后端的数据库、Redis、许可均为 UP，两个前端的 API 代理正常。
