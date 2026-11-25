# 享租客用户端

原 `frontend` 工程迁入本目录。用户端包含内容首页、找房、发帖、通知、消息、个人中心及房东/创作者工作台；平台管理功能位于 `../frontend-admin`。

```powershell
npm ci
npm run dev
npm run build
npm test
npm run test:e2e
```

开发端口 5173，测试预览 4173；仅维护电脑端。启动前端不表示启动后端，真实后端启动仍需明确批准。完整导航、权限与接口约定见 `../docs/frontend-user.md`。
