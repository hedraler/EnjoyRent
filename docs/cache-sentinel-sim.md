# Redis 哨兵部署与换主恢复

本地开发、浏览器测试后端和生产默认从 [application.yml](../backend/src/main/resources/application.yml) 加载哨兵配置。Lettuce 和 Redisson 通过三个哨兵查找 `enjoy-cache` 的主节点。两个哨兵达成一致后，后端还会核对部署侧签发的许可。单机连接仅供测试使用。单台机器上的一主两从和三个哨兵可以应对单个进程故障，整机故障仍会同时影响六个进程。

| 环境变量 | 用途 |
| --- | --- |
| `REDIS_SENTINEL_NODES` | 三个不同的 `host:port`，用逗号隔开。开发默认使用 `app.infra.host` 的 27379、27380、27381，生产显式指定。 |
| `REDIS_SENTINEL_MASTER` | 监控的主节点组名，默认为 `enjoy-cache`。 |
| `REDIS_PASSWORD`、`REDIS_SENTINEL_PASSWORD` | 后端默认共用数据节点密码。外部哨兵凭据不同时单独设置后者。自带 Compose 使用同一口令。 |
| `REDIS_DATABASE` | 逻辑库，默认为 0。兼容原 `REDIS_SIM_DATABASE` 和 `REDIS_SIM_PASSWORD`。 |
| `CACHE_MASTER_PERMIT_FILE` | 应用可读的主节点许可文件。Windows 脚本从仓库根目录解析固定相对路径，生产使用受控绝对路径。未设置路径会阻止启动。运行中许可丢失或失效，登录暂不可用，房源查询限量回源。 |

## 开发部署

在 Windows 项目根目录运行。`Start-Dev.ps1` 已包含以下中间件启动步骤。独立检查时，`-SkipDatabase` 仅跳过项目库结构核对，仍会验证本机 MySQL 容器、Redis、MQ 及其端口。

```powershell
.\infra\scripts\Start-Infra.ps1
.\infra\scripts\Check-Infra.ps1 -SkipDatabase
```

[Compose 哨兵配置](../infra/compose.redis-sentinel.yml)中的三个数据节点和三个哨兵各自运行于独立容器，共享 `cache-network` 的网络命名空间。Windows 与六个进程都能通过 `127.0.0.1` 加对应端口连接，Sentinel 宣告同一地址。数据端口为 `17379–17381`，哨兵端口为 `27379–27381`。当前主节点由哨兵确定，不要假设每次都是 `17379`。独立测试 Redis 使用 `16379`，不参与选主。

[启动脚本](../infra/redis-sentinel/launch.sh)仅在每个节点的私有卷首次生成 `node.conf`。换主后保留新角色和配置代。数据节点开启 AOF，默认内存上限 `192mb`，淘汰策略为 `noeviction`。修改根目录 `.env` 不会重写卷内口令。已有卷时先找回匹配的本机配置。

本机变量以 [.env.example](../.env.example) 为准。`CACHE_MASTER_PERMIT_FILE` 固定为 `.local/windows-dev/cache-primary.properties`。新部署必须在本机核验后签发，不能复制其他部署的许可。开发库和隔离测试库使用不同的业务缓存前缀和登录命名空间。同一业务库的应用实例共用其前缀。

### 本机许可核验与恢复

1. `Start-Infra.ps1` 调用 `Test-SentinelTopology.py deploy-local`。它要求三个不同的 Sentinel 均报告 `sentinel_tilt:0`，对主节点端口、`run_id` 和配置代达成一致，逐个通过 `CKQUORUM`，并核实当前主进程和两个正常复制的副本。
2. 工具逐个检查 AOF、内存上限和淘汰策略，写入 15 秒有效的随机探针键。只有 `WAIT 2 4000` 获得两份确认且三节点读回一致，才进入许可检查。`check-local` 只核验许可，不签发。
3. 首次启动在许可和初始化标记均不存在时签发新许可。重启后复核已有许可，主进程或配置代变化会更新恢复代，旧会话需重新登录。身份未变且原许可有效时沿用旧恢复代。已有初始化标记但许可已被撤下时，普通启动会停止。

若 `/actuator/health/infra` 返回 503、`cachePermit` 为 `DOWN` 或登录出现 `50301`，先分别核对各应用自身的许可状态及撤销原因。`redis=UP` 只表示 Redis 健康检查通过。确认三个哨兵退出 TILT、两个副本在线并检查期间的业务写入。已有有效格式的许可在主节点重启后可通过常规 `Start-Infra.ps1` 复核更新。若已主动撤销、应用曾锁存失效许可，或网络隔离期间仍发生业务写入，先确认已恢复一致且允许开启新会话，再显式轮换。轮换会使原有会话失效。

```powershell
.\infra\scripts\Start-Infra.ps1 -RenewPermit
.\infra\scripts\Check-Infra.ps1 -IncludeApplications
```

第二条要求后端及双端页面已启动。应用尚未启动时改用 `.\infra\scripts\Start-Dev.ps1`。拓扑检查不通过时保留现场，核对 [Docker 中间件部署与维护](Docker中间件部署与维护.md)，不要删除许可标记或关闭保护。

## 生产部署

生产激活 `prod`。已经有外部 Redis 哨兵时，将上表变量写入受保护的 `/etc/enjoy-rent/backend.env`，部署侧签发许可并授予应用只读权限。所有后端共享同一份许可。若使用下面的同机脚本，[systemd 服务](../infra/systemd/enjoy-rent.service.example)会额外加载 `/etc/enjoy-rent/redis.env`，其中同名变量优先。

新建同机部署时，在安装了 Docker Compose、Python 3 和 OpenSSL 的 Linux 主机上，从仓库根目录执行下列命令。需保留 `infra/compose.redis-sentinel.yml`、`infra/redis-sentinel/` 和 `infra/scripts/Test-SentinelTopology.py` 的相对位置。脚本使用独立的数据卷和回环地址，初始化随机口令和首份许可，重复运行时保留有效许可。

```bash
sudo bash infra/redis-sentinel/install.sh
```

已有单机 Redis 的生产环境切换前，先确定旧库中的会话、优惠券队列等数据如何迁移，保留旧卷及回退入口。脚本只创建新服务，不会复制旧库数据。确认数据和新拓扑后再切换应用、更新 systemd 单元并重启。主机或 Redis 主进程重启后，若许可失效，先确认主从状态，再执行 `sudo bash infra/redis-sentinel/install.sh --renew`。轮换会让旧会话失效。

### 外部哨兵签发与分发

在部署端通过受保护的进程环境提供本环境的 `REDIS_SENTINEL_NODES`、主组名及凭据。下例在受限目录生成候选文件。每个哨兵地址须可达，工具还要求获选主节点的主机名或 IP 在所提供的哨兵主机集合内。核实文件权限后，以原子替换方式将同一份许可分发到各实例的 `CACHE_MASTER_PERMIT_FILE`。多个 JVM 在同一主机可读取同一文件。

```bash
python3 infra/scripts/Test-SentinelTopology.py grant-deployment \
  --endpoints "$REDIS_SENTINEL_NODES" \
  --manifest /etc/enjoy-rent/cache-primary.candidate
```

部署工具核对至少两个不同 Sentinel 进程报告的主节点、角色、quorum 和配置代，并连接实际主节点复核 run_id 与角色，每次生成新的 recoveryId。许可附带的 run_id 同样由受保护的 Redis 脚本在实际处理命令的连接上校验。若发生换主、丢失多数票或手动停用许可，公开详情限额回源，布隆阴性旁路，登录状态返回服务不可用。已经丢失过许可的进程会锁存旧 token。

确认各实例连接新主后发布新恢复代。新代使用独立的详情、统计和登录前缀，旧会话须重新登录。随后通过现有维护入口从 MySQL 完成在线核对，确认新代、`H` 和位数组校验均通过，再核查空号的排除计数。旧缓存值和版本键依各自 TTL 过期，布隆对象按宽限与退休登记整代删除。若曾在断网区间接受数据库写入，恢复前即使 Redis 回到同一物理进程也轮换 recoveryId。部署侧撤销旧许可并将新许可分发给全部实例，再允许实例重启或重新接入。

## 验证应用连接

从仓库根目录按[运行手册](runbook.md#启动)准备本机测试环境。离线配置检查使用 JDK 21，覆盖默认、生产、测试及混合配置。第一条 Redis 专项命令检查独立测试 Redis 并追加开发哨兵锁探测，第二条在一次性集群做故障演练。

```powershell
. .\infra\scripts\Common.ps1
Use-DevJava
mvn.cmd -f backend/pom.xml '-Dtest=RedisTopologyTest' test
.\infra\scripts\Test-RedisCache.ps1 -WithSentinelLock
.\infra\scripts\Test-RedisFailover.ps1 -WithJava
```

## 一次性双实例故障验收

[故障脚本](../infra/scripts/Test-RedisFailover.ps1)在本机 Docker Desktop 上使用已拉取的 `redis:7.4` 镜像，生成本轮专用口令、临时容器、六个随机回环端口和独立许可。临时集群关闭 AOF，仅用于验证进程故障。持久卷上的 AOF 和重启恢复需另行检查。

`-WithJava` 先运行 `RedisTopologyIT`、`RedissonBloomHttpIT` 与 `PropertyEventSentinelHttpIT`，再运行双实例 `CacheSentinelHttpIT`。后者在随机 MySQL 库和临时 Redis 中预置旧会话与详情，经两副本复制屏障后退出原主进程，观察重连、许可撤销、重新签发和缓存重建。省略该开关只跑脚本层的故障与复制检查。

原主重新作为副本加入后，脚本再次核验复制、发起主动切换、签发临时许可并复验。清理限于带有本轮标识的临时资源。不要把开发集群的许可或地址传给故障用例。当前执行结果见[完整测试验收报告](完整测试验收报告.md)。

## 2026-12-02 历史实测

以下是当时独立测试主机的记录。`CacheSentinelHttpIT` 在 Redis 7.4 故障专用集群和随机 MySQL 库通过 1/1，用时 50.39 秒。两个 Spring Boot 应用上下文在同一测试 JVM 中监听两个随机 HTTP 端口，各有独立的 Lettuce、Redisson、Caffeine 和订阅连接。六个 Redis/Sentinel 进程共用一套临时容器。数据端口为 39167–39169，哨兵端口为 39170–39172。测试结束后，随机 MySQL 库已清理。当时使用持久卷的六容器 Compose 只通过 `config --quiet` 和 Linux 启动脚本语法检查。

| 实测阶段 | 结果 |
| --- | --- |
| 切主前 | 房源 42 的 Redis 详情、版本及会话撤销均通过实际业务角色校验。夹具把撤销前的详情、版本及会话内容恢复到旧命名空间；两个副本均通过 WAIT 确认后退出原主进程。 |
| 客户端已重连、部署尚未发新许可 | 原主 39167 退出，39169 晋升。两份应用旁路旧缓存，经 HTTP 查询下架房源 42 均为 404、新房源 43 均为 200。各自计数器确认执行了 SQL，旧布隆代停止判否，旧会话访问均为 503。 |
| 新主获得许可 | 两端就同一组新 run_id、配置代 1 和新 recoveryId 达成一致。新主仍存有旧登录与旧详情的完整拷贝。两个节点公开请求仍分别为 404 与 200，旧登录均为 401，重新登录后跨节点访问为 200。 |
| 尚未重建与重建后 | 新许可生效后，原覆盖区间内空号 41 先旁路。重新核对从主库生成新代后，另一节点成功依据新代判否。 |
| 同一物理主节点上丢失许可 | 删除 A 进程正在使用的许可，待其观察到不可信状态后恢复同一份文件，A 仍拒绝该恢复代。重新签发 recoveryId 后两端恢复。 |

退出原主至首次观察到 Sentinel 配置代变为 1 用时 6,375 毫秒；该次观测的 run_id 仍为空。随后 A、B 两个 Redisson 客户端分别在 23:47:11.546 和 23:47:11.860 记录已连到 39169，Lettuce 也连接相同新主。复核三个真实 Sentinel 的报告，全部为 39169、配置代 1、quorum 2，run_id 为 `9622aaee966e03523df60ae4124b979c54cb7000`。后续脚本把故障计时终点收紧至哨兵报告的 run_id 与实际新进程一致。当时的日志路径为 `.local/sentinel-vm-fault-it.log`。
