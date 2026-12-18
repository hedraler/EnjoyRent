# 享租客用户端

原 `frontend` 工程迁入本目录。用户端包含内容首页、找房、发帖、通知、消息、个人中心及房东/创作者工作台；平台管理功能位于 `../frontend-admin`。

```powershell
npm ci
npm run dev
npm run build
npm test
npm run test:e2e
```

开发端口 5173，测试预览 4173。启动前端不会同时启动业务服务。完整导航、权限与接口约定见 [用户端说明](../docs/frontend-user.md)。

AI 找房支持桌面和手机，共享组件来自相邻仓库 `../../rent-agent/web/src`。本工程的依赖锁已包含 Vue 和图标库，无需安装另一份前端依赖来构建站内版。5273 仅代理到 18088 隔离应用和 18019 助手。5173 使用 8088 和 8019。4173 只用于本地模拟测试，预览不代理登录请求。

真实链路用 `node ./e2e/agent-live.mjs` 单独验收，使用独立测试库并在最后取消本次预约。启动条件、辅助用例、证据位置和停止命令见 [联调说明](../../rent-agent/docs/integration.md)。
