# 享租客 Windows 本地开发环境部署指南

日常使用者可先运行下方第一条命令，看到两个 Vue 地址后，按[演示指南](项目演示操作指南.md)登录。需要在本机做持久化联调时，用带测试后端的入口。所有命令以项目根目录为工作目录。

```powershell
.\infra\scripts\Start-Dev.ps1
```

```powershell
.\infra\scripts\Start-Dev.ps1 -WithTestBackend
.\infra\scripts\Check-Infra.ps1 -IncludeApplications -WithTestBackend
```

该环境只对本机开放。Spring Boot、两个 Vite 进程和验收工具在 Windows 上运行。MySQL、Redis、Sentinel、RocketMQ 与 Dashboard 由同一组本机 Compose 文件管理。日常启动不依赖外部开发机、端口转发或远程容器引擎。

## 地址与用途

| 打开位置 | 用途 |
| --- | --- |
| [用户端](http://127.0.0.1:5173/) | 房源、社区、预约、房东和创作者工作台 |
| [管理端](http://127.0.0.1:5174/) | 只有管理员可进入业务概览和办理页 |
| [后端健康](http://127.0.0.1:8088/actuator/health/infra) | 总状态和 `components` 中的 `db`、`redis`、`cachePermit` 状态都应为 `UP` |
| [开发 API 状态](http://127.0.0.1:8088/api/health) | 应用名为 `enjoy-rent-backend` |
| [RocketMQ Dashboard](http://127.0.0.1:8082/) | 查看本机集群、主题、路由和消费组 |
| [隔离后端健康](http://127.0.0.1:18088/actuator/health/infra) | 仅在启动测试应用后可用 |

前端使用 `/api` 和 `/ws` 同源反向代理到 8088。登录和 WebSocket 请全程使用 `127.0.0.1`。登录状态按浏览器来源与用户端、管理端各自的存储键区分。用同一个浏览器的多个普通标签登录用户端会共享同一身份。演示多方互动时使用不同浏览器配置文件或独立浏览器上下文。

## 本机准备

本次复用了 Windows 11、WSL2、Docker Desktop 的 Linux 引擎 29.9.2、Docker Compose 5.6.1、JDK 21.0.9、Maven 3.9.9、Node.js 22.18.0、npm 10.9.3、Python 3.11、Git 2.48.1 和 Microsoft Edge。推荐使用 PowerShell 7，脚本保留 Windows PowerShell 5.1 入口。前端要求 Node.js 至少 22.18.0。初次安装或本机没有对应依赖时，需要能访问镜像和项目依赖仓库。

```powershell
wsl.exe --list --verbose
docker.exe context inspect desktop-linux --format '{{.Endpoints.docker.Host}}'
docker.exe --context desktop-linux version
docker.exe --context desktop-linux compose version
. .\infra\scripts\Common.ps1
Use-DevJava
java.exe -version
mvn.cmd -version
node.exe -v
npm.cmd -v
& (Get-DevPython) --version
git.exe --version
```

- 已安装 Docker Desktop 但引擎还没运行时，`Start-Infra.ps1` 会尝试启动并等待。Docker CLI 使用 `desktop-linux` 及本机 Linux 引擎命名管道。不会切换系统默认上下文。
- 可在当前终端设置 `ENJOY_JAVA_HOME` 指向 JDK 21 根目录，`ENJOY_PYTHON` 指向 Python 3.11 解释器。`Use-DevJava` 检查编译器与版本，并只调整当前进程的 Java 路径和 Maven 编码选项。内置检查优先复用现有工具。
- Python 助手需要 `infra/scripts/requirements-dev.txt` 中的 PyMySQL、cryptography、bcrypt、python-dotenv。缺少依赖时准备 `.local/windows-dev/python` 虚拟环境。前端缺少 Vite 时，启动和验收脚本都执行 `npm.cmd ci`，包含开发依赖，并把安装缓存放在 `.local/windows-dev/npm-cache` 内。更改锁文件后，先停止相应前端，在其目录执行 `npm.cmd ci --include=dev --cache ..\.local\windows-dev\npm-cache`，再重启前端。
- 目录可以包含中文和空格。脚本按自身路径定位仓库，数据库脚本按 UTF-8 读取文本，容器入口脚本保留 LF。PowerShell 中用 `npm.cmd`、`mvn.cmd` 可避开同名脚本代理的执行策略问题。不要为运行本项目修改全局执行策略。
- 离线联调已备好演示房源和照片。外部地理服务需要单独配置 `AMAP_WEB_SERVICE_KEY`，留空时不应把模拟定位结果当作实时服务结果。

## 首次启动做了什么

1. `Initialize-DevConfig.ps1` 对照根目录 `.env.example` 生成或补齐本机 `.env`。首次空环境为开发账号、测试账号、容器管理账号、Redis 和演示用户生成随机口令。已有数据卷但对应口令缺失会中止，以免新凭据与旧数据不匹配。不要把示例文件覆盖到已有配置上。
2. `Start-Infra.ps1` 检查 Docker、拉取缺失镜像、启动本项目容器、等待副本与哨兵收敛、核验主节点许可，按实际类型准备消息主题。详见[中间件手册](Docker中间件部署与维护.md)。
3. `Init-Database.ps1` 按当前结构计划安装或核对开发库。既有结构只接受已知、可核对的增量，不会批量执行历史 SQL。未知结构或已有非演示业务用户时先查[数据库手册](数据库初始化与恢复指南.md)。
4. `Start-Backend.ps1` 在新环境的默认目录创建 JWT 密钥对与产权身份密钥。每次实际启动前先检查产权密钥和两库身份，缺文件、内容不符或核验失败时保留当前服务。Maven 生成可执行 JAR，再把独立副本启动到 `.local/windows-dev`，运行时不锁住 `backend/target`。日常启动跳过测试，验收时另跑 `Verify.ps1`。
5. `Seed-Demo.ps1` 经真实接口完成审核、发布、合作、充值和基础交互。已建种的库使用完成标记，重复启动不会二次充值。`Start-Frontend.ps1` 监听两个固定端口，拒绝抢占已被其他程序占用的端口。
6. 可选的 `-WithTestBackend` 使用不同的 MySQL 用户、数据库、上传目录、Redis 逻辑库和键前缀、消息主题与消费组、JWT 签发者和受众。日常的 5173 和 5174 始终连接开发后端。最后检查各服务健康和两端反向代理。

本地文件包括 `.env`、`.local/keys/`、`.local/windows-dev/cache-primary.properties`、附件及备份。保留原文件并限制读取范围。不要复制密钥到脚本、工单、聊天、截图或版本库。新演示用户见[项目演示操作指南](项目演示操作指南.md)。

本机启动脚本固定使用本项目配置和端口。启动子进程时排除终端继承的 Spring 配置位置、数据源、Redis、MQ、身份密钥和 JVM 参数覆盖项。Vue 不接收这些后端配置。Compose 同样使用仓库根目录的 `.env`，成功或失败均会恢复调用方进程中的同名变量。生产启动方式保持独立。

## 日常操作

| 场景 | 在根目录执行 |
| --- | --- |
| 重建并重启两个 Java 进程和前端 | `.\infra\scripts\Start-Dev.ps1 -WithTestBackend -Restart` |
| 只更新开发后端 | `.\infra\scripts\Start-Backend.ps1 -Restart` |
| 使用刚打包的同一份代码更新隔离后端 | `.\infra\scripts\Start-Backend.ps1 -TestDatabase -SkipBuild -Restart` |
| 只重启管理端 | `.\infra\scripts\Start-Frontend.ps1 -Client admin -Restart` |
| 只停止测试后端 | `.\infra\scripts\Stop-Dev.ps1 -OnlyTest` |
| 停写，保留中间件运行 | `.\infra\scripts\Stop-Dev.ps1 -KeepInfra` |
| 停止全部项目服务并保留卷 | `.\infra\scripts\Stop-Dev.ps1` |

已在运行的进程默认复用，源代码或进程配置更改后加 `-Restart`。`-SkipBuild` 仅适合已确认产物与源码一致的情况。进程记录位于 `.local/windows-dev/*.process.json`，包含进程号、启动时间、可执行文件和日志路径。只停止能验证路径、进程号和启动时间的本工作区进程。停止前请先结束正在办理的交易，关闭正在编辑的页面。

## 复验

```powershell
# 默认包验证、用户端单测、双端类型检查及构建
.\infra\scripts\Verify.ps1

# 增加数据库与模拟浏览器。前端专项可单用 -Stage Frontend -WithBrowser
.\infra\scripts\Verify.ps1 -IncludeDatabase -WithBrowser

# 需已运行 -WithTestBackend，增加隔离真实 HTTP、浏览器和双端联调
.\infra\scripts\Verify.ps1 -IncludeDatabase -WithBrowser -WithLive
```

测试结果写到 `.local/windows-dev/verify-<时间>/summary.json` 和同目录的分项日志。预览端口 4173、4174 用于模拟 API。真实验收脚本临时使用 5273、5274、5373、5374 访问 18088，结束自动关闭代理。浏览器写入的隔离记录保留在测试库，Java 的临时业务场景另建随机数据库。不要并行运行两个 Maven 构建，也不要在测试中途停机。故障注入及整组重启单独执行，见[完整测试验收报告](完整测试验收报告.md)。

检查摘要时，先确认 `completed` 为真，`database`、`browser`、`live` 对应本次选项，再逐项核对 `exitCode=0` 和 `verified=true`。中途失败会保留已执行步骤，不能把单个构建成功视作全部通过。Maven 还核对实际执行的测试类和跳过数量。当前 Windows 用户不能创建符号链接时，只允许 `LocalFileStorageTest` 的一项平台条件跳过。运行 `.\infra\scripts\Test-FileStorageLinux.ps1` 在断网、只读、非 root 的临时 Linux 容器内补测同一个测试类。

`formatVersion=4` 保留第 2、3 版的 14 个必需步骤。首次安装依赖时可能另有安装步骤。最后一项 `session-live-tabs` 会依次启动 5273、5274，连接 18088。用户端和管理端各建立两个同源标签。单独复测可在两个临时端口空闲时执行 `node.exe frontend-user/e2e/windows-session-live.mjs`。

在 `session-live-tabs.log` 中，两端都要看到 `SESSION_LIVE`、`SESSION_QUEUE` 和 `SESSION_CLOSE` 各一条，对应摘要中的 `passed=2`、`queued=2`、`loggedOut=2`。用户端另有一条 `SESSION_SOCKET`，连接、认证与关闭各 6 次，对应 `sockets=6`。含义见[双标签操作](项目演示操作指南.md#同一浏览器的两个标签)。早期第六轮只检查迟到响应。任何真实页面步骤出现 HTTP 或 WebSocket 代理报错，都需要查原日志，不能只看最后的成功行。若连续运行登录专项出现 429，等限流窗口结束再试，保留限流配置。

从第 3 版起， `user-live-views-and-journeys` 另有 `lightDrawers=10`、`darkDrawers=2`。房东的推广合作和创作者的寻找合作均需有可读的演示记录。页面摘要的 `recordFields` 记录实际检查的字段数，`clippedFields` 和 `creatorTableOverflow` 应为 0。`drawers` 中每个角色按宽度记录抽屉越界、内容裁切和合作写请求数，均应为 0。若已手动改动隔离数据，先核对是否还有创作者可以申请的房源和房东收到的报价。不要删除历史订单或重置数据库以凑齐用例。

从第 3 版起，预约检查还会读取 18088 的真实日历、房源和出租状态。1440 和 390 像素的两个独立页面使用固定的跨年时间，每个页面的 `writes` 应为 0。实际创建与退款使用正常时钟。`bookingTime` 记录表单打开、加载完成、默认值与实际提交的时间，离线校验会按分钟复算并核对第一条预约回执。

第 4 版要求管理端检查真实预约页面的房源名、房间名及编号。管理操作至少 30 项，`roomBookings=2`。请保留隔离库中「听雨西庭」或「栖岸新里」的一套分间演示房源，含两个可约单元。测试租客创建两条预约后立即取消，脚本要求均为未付款，按 320、390 像素分别核查。`admin-live-decisions.log` 中应有一行 `ADMIN_ROOMS bookings 2 cancelled 2 unpaid 2 widths 320 390`。详见[管理端预约核对](管理端页面验收.md#预约房间与窄屏复核)。

需要单独复测评论区和业务通知时，在 5273 空闲且隔离服务运行时执行 `node.exe frontend-user/e2e/windows-suite.mjs reading`。这项复测包含首页、作者主页和房源旧链接的亮暗主题弹窗，随后登录演示账号查看通知与帖子。弹窗阶段使用访客身份，要求服务端写请求为 0。登录阶段会记录本人浏览历史，结束后退出。截图与摘要在 `.local/user-reading/` 和 `.local/user-live/` 下各自的时间目录。详见[业务通知与帖子阅读](用户端页面验收.md#业务通知与帖子阅读)。

新版页面摘要的 `controls` 对应通知、访客帖子和两个工作台帖子。逐宽度核对通知的 3 处及每篇帖子的 7 处控件，`errors` 应为空。完整验收的亮暗页面也包含这些检查。早期记录没有此字段，保留原始测量。

按输出目录名中 `verify-` 后面的完整编号可离线复查。脚本根据记录版本核对必需分项和日志、7 个证据目录、视口和 PNG 数据块、四角色核账、同笔预约付款及退款、WebSocket 双向活动与管理操作。无需启动 Java 或登录，不改写证据。第 1 版 13 步没有双标签结果，预约至少 58 项。第 2 至 4 版各有 14 步，预约检查至少 63、64、64 项。仅构建、仅模拟、未完成或早于 250 个亮色视图的旧版运行不满足这项检查。

```powershell
. .\infra\scripts\Common.ps1
$run = Read-Host '输入完整运行编号，例如 20261216-192820-465'
& (Get-DevPython) -B -X utf8 .\infra\scripts\Check-VerificationEvidence.py $run
if ($LASTEXITCODE -ne 0) { throw '验收证据核对未通过' }
```

## 常见问题

| 现象 | 处理 |
| --- | --- |
| Docker 连接失败 | 在 Docker Desktop 确认 Linux 容器与 WSL2 引擎就绪，再查上面的版本命令。不清卷或重置 WSL |
| 配置冲突 | 以根目录 `.env` 为准。少数独立专项检测到测试账号冲突时会拒绝运行，按提示检查当前终端同名变量。不要贴出 `.env` 或 `docker compose config` 的展开内容 |
| 端口已被占用 | 用 `Get-NetTCPConnection -State Listen -LocalPort 8088` 查看监听者，先确认是否为本项目。只有 MySQL 和独立 Redis 支持直接更改模板中的端口 |
| 已有密钥缺少一个文件 | 恢复匹配的本地密钥对。不要生成一半新密钥或复用其他环境的签名 |
| 产权密钥核验失败 | 先按[数据库指南](数据库初始化与恢复指南.md)核对原始 32 字节密钥、来源环境和两个库，保留原文件与当前进程。指纹不能恢复密钥 |
| `npm ci` 写入全局缓存时出现 `EPERM` 或 `-4048` | 使用项目脚本或上述带 `--cache` 的安装命令即可，无需修改系统目录权限 |
| 首次安装报 `ECONNRESET` 或 `-4077` | 先看 `user-install.log` 或 `admin-install.log` 和项目缓存下的 `_logs`。网络恢复后，先停掉对应的前端，在受影响的前端目录重跑 `npm.cmd ci --include=dev --no-audit --no-fund --cache ..\.local\windows-dev\npm-cache`，再从根目录重新验收。保留锁文件及完整性检查 |
| `cachePermit=DOWN`、健康组 503 或登录返回 `50301` | 对照[中间件手册](Docker中间件部署与维护.md#redis-选主与许可)核验两个应用、当前主从与三哨兵，必要时重新签发许可。恢复代变化后要重新登录。旧版健康组若缺少该项，先更新应用 |
| 健康接口正常但页面异常 | 检查 5173 或 5174 的 `/api/health`、当前端口和当前角色。应用健康组核对数据库、Redis 和本应用的主节点许可。MQ 另由 `Check-Infra.ps1` 核对 |

开发脚本使用本机 demo 配置。生产部署继续通过 `application-prod.yml`、单独的密钥、目录、域名和中间件参数配置。不要把开发的固定端口、演示账号或开发配置复制到公网服务。

## 本机复验记录

12 月 17 日在两个带中文和空格的全新目录用相同的 885 个文件复验。没有带入 `.env`、项目密钥、历史附件、依赖或编译结果。保留本机 JDK、Maven 仓库、Node.js 和 Edge。首份副本下载过程中发生连接重置，第二份按原锁文件从空的 npm 项目缓存安装。用户端 109 个包、管理端 78 个包，逐一核对版本和完整性声明。`Verify.ps1 -WithBrowser` 全部 8 步通过。真实中间件和 WebSocket 另外在主工作区执行，详见[测试报告](完整测试验收报告.md#不带本机配置的安装)。
