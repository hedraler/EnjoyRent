# 享租客 EnjoyRent

租客从社区或找房页进入出租单元，预约看房并办理租赁。房东管理房源、接待、合同与推广预算，创作者发布推广内容并查看收益，管理员核验资质、争议和账本。所有付款、抵扣、退款和奖励都使用模拟资金。

## AI 找房

用户端 [找房页](http://127.0.0.1:5273/find) 提供「AI 找房」入口。登录后可在 [站内对话](http://127.0.0.1:5273/agent) 搜索历史、比较房间、预约并查看本人订单。用户端直接编译同级 `rent-agent/web/src` 里的共享对话组件。开发和构建请保持两个项目相邻。独立演示使用 8018，不能作为站内 API。

已有本机中间件和已填充的隔离测试库时，在本仓目录执行以下命令。首次使用先安装 `../rent-agent` 的项目依赖，已有虚拟环境可复用。

```powershell
.\infra\scripts\Start-Backend.ps1 -TestDatabase
.\infra\scripts\Start-Assistant.ps1 -TestDatabase -WithFrontend
```

启动完整日常开发环境可为下方 `Start-Dev.ps1` 增加 `-WithAssistant`。单独停止测试助手和 5273 前端用 `.\infra\scripts\Start-Assistant.ps1 -TestDatabase -WithFrontend -Stop`。详见[界面与业务边界](docs/AI找房设计.md)及[跨项目启动与联调](../rent-agent/docs/integration.md)。

## 在 Windows 上运行

在项目根目录打开 PowerShell。需要 Docker Desktop 的 Linux 引擎、JDK 21、Maven、Node.js 22.18 及以上、npm 和 Python 3.11。浏览器验收使用 Microsoft Edge。首次安装、版本检查和常见问题见 [Windows 本地部署指南](docs/Windows本地开发环境部署指南.md)。

```powershell
.\infra\scripts\Start-Dev.ps1 -WithTestBackend
```

打开[用户端](http://127.0.0.1:5173/)或[管理端](http://127.0.0.1:5174/)。用户端可分别登录 `demo_tenant`、`demo_owner`、`demo_creator`，管理端用 `demo_admin`。本机初始密码见根目录 `.env` 的 `DEMO_PASSWORD`，请在本机编辑器查看。多个普通标签共享用户身份，演示双方操作请用不同的浏览器配置文件。

日常开发可省略 `-WithTestBackend`。两个前端代理到 [8088 开发应用](http://127.0.0.1:8088/actuator/health/infra)，[18088 测试应用](http://127.0.0.1:18088/actuator/health/infra)供隔离联调。中间件由本机 Compose 工程 `enjoy-rent-dev` 管理，可在 [Dashboard](http://127.0.0.1:8082/) 查看消息。Java 和两个 Vue 服务均运行在 Windows。

```powershell
# 检查两个后端的数据库、Redis 和主节点许可，另验前端代理、哨兵拓扑和消息服务
.\infra\scripts\Check-Infra.ps1 -IncludeApplications -WithTestBackend

# 串行完成构建、模拟接口测试和真实联调，在隔离库留下合法业务记录
.\infra\scripts\Verify.ps1 -IncludeDatabase -WithBrowser -WithLive

# 结束本项目进程并停止其容器，保留数据卷、附件和配置
.\infra\scripts\Stop-Dev.ps1
```

两个后端的健康组都要求 `db`、`redis`、`cachePermit` 为 `UP`。如果数据库和 Redis 可达但应用拒绝许可，先按[中间件手册](docs/Docker中间件部署与维护.md#redis-选主与许可)核对当前主从及三个哨兵。完成整套验证后，可按[Windows 指南](docs/Windows本地开发环境部署指南.md#复验)中的运行编号离线复核分项、截图和资金流水。

## 从哪里开始

| 目标 | 入口 |
|---|---|
| 演示退订、成交、收益与核账 | [四角色演示](docs/项目演示操作指南.md) · [确认的业务规则](docs/confirmed-decisions.md) |
| 调试接口与会话 | [Apifox 导入说明](docs/apifox/导入说明.md) · [OpenAPI 文件](docs/apifox/enjoy-rent.openapi.json) · [WebSocket 协议](docs/conversations-websocket.md) |
| 部署、备份及恢复 | [Docker 中间件](docs/Docker中间件部署与维护.md) · [数据库与附件](docs/数据库初始化与恢复指南.md) |
| 找到问题、修复和证据 | [任务清单](docs/全项目完善任务清单.md) · [开发记录](docs/开发与修复记录.md) · [完整测试验收报告](docs/完整测试验收报告.md) |
| 复核实际页面和资金变化 | [用户端](docs/用户端页面验收.md) · [管理端](docs/管理端页面验收.md) · [四角色浏览器流程](docs/跨角色浏览器验收.md) |
| 排查查询、缓存与异步任务 | [后端验收](docs/后端业务验收.md) · [RocketMQ 验收](docs/RocketMQ专项验收.md) |

`backend/` 是 Spring Boot 模块化单体，`frontend-user/` 与 `frontend-admin/` 是两个独立的 Vue 应用。`infra/` 包含 Compose、配置、SQL 和 PowerShell 工具。建库通过 `Init-Database.ps1` 执行已核对的初始化计划。历史 SQL 有不同的前置版本，不能批量回放。

`.env`、`.local/keys/`、私有文件及数据库备份只保留在受保护的本地位置。恢复时需要匹配的产权身份密钥和本机 Windows 用户。请保留原件，切勿把开发配置或演示账号用于生产。
