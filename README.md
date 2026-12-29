# EnjoyRent · 享租客

基于 **Java 21、Spring Boot 4 和 Vue 3** 的租房平台。从社区帖子或 AI 对话发现房源，预约看房，再与房东完成签约和付租。平台使用模拟资金。

[快速开始](#快速开始) · [启动完整环境](#启动完整环境) · [架构](#架构) · [网关路由](backend/enjoy-gateway/src/main/resources/routes.tsv) · [RentAgent](https://github.com/hedraler/RentAgent)

## 功能

| 角色 | 主要操作 | 演示账号 |
| --- | --- | --- |
| 租客 | 筛选房源、对比通勤、预约看房、签约付租 | `demo_tenant` |
| 房东 | 发布房源、接待看房、管理合同和优惠券 | `demo_owner` |
| 创作者 | 发布推广内容、与房东合作、查看收益 | `demo_creator` |
| 管理员 | 审核资质、处理投诉、核对资金流水 | `demo_admin` |

## 快速开始

先用模拟接口体验预约和签约流程，无需启动数据库或后端。Windows 需要 Git、Node.js 22.18+、npm 和 Edge。

用户端会编译 RentAgent 的对话组件。在 PowerShell 中将两个仓库克隆到同一父目录，保留下面的目录名。

```powershell
git clone https://github.com/hedraler/enjoy-rent.git
git clone https://github.com/hedraler/RentAgent.git rent-agent
Set-Location .\enjoy-rent

npm.cmd --prefix ..\rent-agent\web ci
npm.cmd --prefix .\frontend-user ci
npm.cmd --prefix .\frontend-user run build
npm.cmd --prefix .\frontend-user run test:e2e -- journey.spec.ts --headed
```

Playwright 会在 Edge 中自动演示看房预约、到场核验和签约等操作，测试结束后关闭浏览器。

<details>
<summary>管理端示例与 Java 构建</summary>

在 `enjoy-rent` 根目录执行。Java 构建需要 JDK 21 和 Maven 3.9，先用 `mvn.cmd -version` 确认 Maven 使用的 JDK。

```powershell
npm.cmd --prefix .\frontend-admin ci
npm.cmd --prefix .\frontend-admin run build
npm.cmd --prefix .\frontend-admin run test:e2e -- overview-recovery.spec.ts --headed
mvn.cmd -B -ntp -f .\backend\pom.xml package
```

</details>

## 启动完整环境

**仅适用于已部署的 Windows 主机。** 完整环境依赖本机密钥、已迁移的业务库和 Docker 数据卷。仓库不含这些运行数据，`Start` 不会初始化空环境。

使用原部署账号和已配置的 JDK 21、Maven、Node.js、Python 3.11 环境，启动 Docker Desktop 的 Linux 引擎。在 `enjoy-rent` 下逐条执行，预检通过后再启动。

```powershell
.\infra\scripts\EnjoyRent.ps1 Preflight -Environment dev
.\infra\scripts\EnjoyRent.ps1 Start -Environment dev
.\infra\scripts\Check-Infra.ps1 -Environment dev -IncludeApplications
```

[用户端](http://127.0.0.1:24131/) · [AI 找房](http://127.0.0.1:24131/agent) · [管理端](http://127.0.0.1:24132/) · [网关健康检查](http://127.0.0.1:24100/actuator/health/infra)

演示密码见本机 `.local/ms-261218/lab.json` 的 `DEMO_PASSWORD` 字段，请勿分享或提交此文件。

执行 `.\infra\scripts\EnjoyRent.ps1 Stop -Environment dev` 可停止服务并保留数据卷。

## 架构

[用户端](frontend-user/) 和 [管理端](frontend-admin/) 通过 Spring Cloud Gateway 访问用户、房源、交易、钱包、推广、消息和搜索七个 Java 服务。网关将 `/api/agent/v1/**` 转发给独立运行的 RentAgent。

- **检索与缓存** · [搜索服务](backend/enjoy-search/) 用 Elasticsearch 检索房源和帖子。房源与推广服务支持 [Caffeine 和 Redis 两级缓存](backend/enjoy-platform/src/main/java/com/enjoyrent/infrastructure/cache/BusinessCache.java)。
- **服务通信** · [Dubbo Triple 与 Protobuf](backend/enjoy-rpc/src/main/proto/enjoy.proto) 支持 Java 服务间查询和 Python gRPC 工具调用。
- **房东工作台** · 开启[并发查询](backend/enjoy-trade/src/main/java/com/enjoyrent/owner/workspace/WorkspaceReads.java)后，房源、推广和钱包分别使用有界线程池，共享请求截止时间。
- **预约通知** · [事务发件箱](backend/enjoy-trade/src/main/java/com/enjoyrent/booking/mq/BookingOutbox.java) 记录看房申请获批后的通知和付款超时任务，由 RocketMQ 异步投递。

## dev-hk 的 Agent 调用链

在启用了 Nacos 动态发现的环境中，前端始终访问网关的 `/api/agent/v1/**`。[ServiceTargets](backend/enjoy-discovery/src/main/java/com/enjoyrent/discovery/ServiceTargets.java) 将请求路由到 `lb://enjoy-agent`，只接受当前环境中声明 `ms-role=multi-agent`、`ms-api=agent-v1` 的完整应用实例。Agent 在回环地址上动态分配端口，重启或增减副本后无需修改前端地址。

一次找房会经过两个方向的校验。

1. 网关把会话请求转发给 Agent，通过 SSE 返回进度、审核后的正文与正式房源卡片。
2. 获准的工具调用通过 Triple 回到 [ToolGateway](backend/enjoy-gateway/src/main/java/com/enjoyrent/edge/ToolGateway.java)。网关逐次检查调用证明、委托和路由，读取索引上下文、召回候选并核验房源。服务端成功响应与客户端收到签名结果需要分别核对。

网关在发布就绪状态前用 [ToolCodec](backend/enjoy-gateway/src/main/java/com/enjoyrent/edge/ToolCodec.java) 在内存中验证编解码，并初始化 HTTP 客户端。用户服务的 [ReadPreparation](backend/enjoy-platform/src/main/java/com/enjoyrent/transport/ReadPreparation.java) 在服务发现后创建六路管理员读取引用。这些准备动作不带用户身份，也不查询业务数据。实际读取仍受权限和截止时间约束。

排查时先核对 Nacos 中的应用实例与元数据，再检查网关的 `rpc_tool_codec_ready` 和用户服务的 `rpc_preconnect_complete` 事件。用同一请求号关联浏览器、网关与工具回执。可参阅 [发现测试](backend/enjoy-discovery/src/test/java/com/enjoyrent/discovery/ServiceTargetsTest.java)、[协议测试](backend/enjoy-gateway/src/test/java/com/enjoyrent/edge/ToolCodecTest.java) 与 [管理员读取测试](backend/enjoy-user/src/test/java/com/enjoyrent/admin/AuditDiscoveryTest.java)。
