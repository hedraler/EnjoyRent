# 首页房源帖子浮窗与互动

日期：2026-11-23。首页现有推荐项是公开房源，本次以房源ID作为房源帖子的稳定标识；社区分享仍使用原有帖子接口，两个领域不混用ID。

## 页面行为

11 月桌面版本点击房源卡片后打开原生模态对话框，保留搜索、分页和滚动位置。左侧为图片，右侧依次为固定房东栏、独立滚动的正文评论和固定互动栏。当前帖子和房源入口、窄屏布局见[双端工程边界](frontend-user.md)与[用户端验收](用户端页面验收.md)。

图片支持左右按钮、方向键和序号选择，失效时保留文字和占位提示。点击关闭、Esc或遮罩可关闭，键盘焦点在浮窗内循环，关闭后返回原卡片。“查看完整房源”继续进入 `/homes/{id}`，保留预约、出租状态与咨询流程；Ctrl/Command点击卡片仍使用链接原有行为。

匿名可浏览正文、房东公开昵称及评论，互动时跳转登录；登录返回 `/?homePost={id}` 自动打开该房源浮窗。点赞、收藏等待服务端成功后才更新状态。评论失败保留草稿，并为相同正文保留UUID重试，避免响应丢失导致重复评论；加载更多失败保留已有评论并重试原页。本人评论或管理员可以删除评论。

房东栏读取 `user_profile.display_name/bio`，未设置昵称时以账号展示名回退；不用实名、手机号、产权材料或私有门牌填充界面。正文与评论按纯文本显示。设计图内的昵称、评论及计数均来自浏览器测试夹具。

## API

统一响应为 `ApiResponse<T>`；写入使用Bearer JWT，身份从认证上下文取得。

| 方法与路径 | 登录 | 作用 |
| --- | --- | --- |
| GET `/api/properties/{id}` | 否 | 读取当前公开正文与图片，沿用原接口 |
| GET `/api/properties/{id}/social` | 否 | 房东公开资料、点赞/收藏/评论总数；带JWT时返回本人的选中状态 |
| GET `/api/properties/{id}/comments?page=1&size=20` | 否 | 按发布顺序分页读取未删除评论，每页1至50条 |
| PUT / DELETE `/api/properties/{id}/like` | 是 | 幂等设置/取消本人点赞，返回最新互动信息 |
| PUT / DELETE `/api/properties/{id}/favorite` | 是 | 幂等设置/取消本人房源收藏，返回最新互动信息 |
| POST `/api/properties/{id}/comments` | 是 | 提交 `{body, requestId, replyToCommentId?}`，返回持久化评论或回复 |
| PUT/DELETE `/api/properties/{id}/comments/{commentId}/like` | 是 | 幂等点赞或取消本人对该评论的点赞 |
| DELETE `/api/properties/{id}/comments/{commentId}` | 是 | 评论作者或管理员软删除评论 |

评论为 1 至 1000 字的非空文字，`requestId` 为 UUID。同一房源、作者和 UUID 重试返回原评论。更换正文、回复目标或删除评论后复用该 UUID 均返回 409。非公开房源的互动读写返回 404，未登录写入返回 401，非管理员删除他人评论返回 403。评论响应含 ID、作者公开资料、正文、时间、回复目标及点赞计数和本人状态。评论关系见[历史 SQL](../infra/sql/create_post_comment_tables.sql)，当前安装使用[初始化指南](数据库初始化与恢复指南.md)，公开主页与回复接口见[清单](apifox/导入说明.md#接口清单)。

互动写入与房源上下架共享房源行锁。点赞和收藏使用联合主键去重；评论使用 `(property_id, author_user_id, request_id)` 唯一键，删除保留幂等记录。新房源收藏位于 `property_post_favorite`，与社区分享的 `post_favorite` 分开存储。

## 结构安装与验证

增量文件为 `infra/sql/create_property_post_tables.sql`，依赖既有 `app_user`、`rental_property` 与 `user_profile`。新增 `property_post_like`、`property_post_favorite`、`property_post_comment` 三张表，不改写原业务表。

`infra/scripts/InstallPropertyPostSchema.java` 默认仅检查，显式 `install` 才安装缺少的完整增量；只连接本机 `127.0.0.1:13306/enjoy_rent`，从环境或忽略的 `.env` 在内存读取凭据。检测到部分安装或不兼容表结构时拒绝覆盖，不启动应用。

本机执行结果：安装前确认三张表均缺失，安装后全部为 `VERIFIED`；未改写既有记录、未启动HTTP后端。其他环境需由迁移账号显式执行上述增量，并为运行账号授予新业务表的必要读写权限。

验证使用JDK21：

```powershell
mvn -f backend/pom.xml "-Dtest=PropertyPostWebTest,OwnerCatalogWebTest,PropertyPostPersistenceIT" test
cd frontend-user
npm test
npm run build
npm run test:e2e
```

后端14项测试通过，其中4项使用随机独立MySQL库核验真实SQL、并发、评论幂等、删除权限及下架访问边界；测试库已清理。浮窗初版通过22项前端单元测试和54项浏览器测试。后续按用户要求删除2项手机端用例，只维护电脑端验证；本次清理没有修改后端代码或数据库。浏览器业务API使用夹具，不将模拟接口记作真实HTTP联调。

移除手机端代码后的类型检查、生产构建与52项电脑端浏览器测试全部通过。`PropertyPostController`、`PropertyPostService`、`PropertyPostContracts` 和 `SecurityConfig` 的文件摘要与清理前一致。

截图：[电脑端浮窗](designs/enjoy-rent-post-desktop.png)。已对真实渲染截图自查，检查电脑端四分区布局、图片裁切、固定栏和文字层级。

## 2026-11-24 互动通知增量

点赞、收藏和评论首次写入时同步追加通知，取消互动保留历史；房东资料栏支持关注。评论契约增加可选 `replyToCommentId`，检查父评论归属并保留 UUID 去重。新版评论读取依赖新增 `property_comment_reply` 表，升级需执行 [通知与关注增量](social-notifications.md)，原三表安装工具不能代替本次增量。
