# 通知界面与用户关注

2026-11-24。桌面通知页为 `/notifications`，沿用松石绿主题。全站仅在 `App.vue` 挂载一份固定侧栏，共用 `DiscoverySearch.vue` 顶部搜索；通知分类栏保持固定，右下方通知列表独立滚动。原预约、咨询、申诉等业务通知通过「业务通知」进入原服务页，其他业务页面继续可用。

## 发布房源权限

侧栏和顶部「发布房源」仅在当前账号具有 `OWNER` 时显示，统一指向 `/my-properties/new`。创建、编辑及管理路由通过 `loadMe()` 校验真实角色：匿名跳转登录，非房东无法进入发布表单。后端 `/api/owner/**` 继续要求 `ROLE_OWNER`，未兼任房东的管理员也不能发布。房东认证仍可从更多服务进入。

## 通知与当前关系

- 评论：头像、公开昵称、日期、正文、回复按钮、当前房源第一张图片。删除评论后显示「该评论已删除」；房源下架后显示不可访问，不返回旧正文或首图。
- 赞和收藏：区分「赞了你的房源」与「收藏了你的房源」，显示操作者、日期与首图。
- 新增关注：显示操作者、日期和基于当前关系的按钮。已取消关注的历史记录仍保留，说明显示「曾关注过你」。

用户资料尚无照片头像字段，因此使用昵称首字头像，不请求第三方头像。列表支持分页、空状态、失败重试、键盘切换分类，返回浏览器窗口时刷新当前关系。首图打开原房源浮窗，关闭后保留通知页位置。

| 我当前关注对方 | 对方当前关注我 | 按钮 | 操作 |
| --- | --- | --- | --- |
| 否 | 是 | 回关 | 关注对方 |
| 是 | 是 | 互相关注 | 取消本人对对方的关注 |
| 否 | 否 | 关注 | 关注对方 |
| 是 | 否 | 已关注 | 取消本人对对方的关注 |

双向状态在数据库中分别查询，不从历史通知推断。通知列表及关注写入响应均返回当前状态，同一操作者的多条记录一起更新。

回复提交真实 `replyToCommentId`，服务器确认父评论仍存在且属于同一公开房源。回复与普通评论共用 UUID 去重，重试不重复写评论或通知；同一 UUID 不能改用于其他父评论。房东及被回复评论作者收到通知，同一接收人仅一份，不通知自己。删除评论保留请求标识与历史通知。

## API 与事务

以下接口均要求登录，接收人或操作者仅从 JWT 提取：

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| GET | `/api/activity-notifications?category=comments&page=1&size=20` | 本人评论通知 |
| GET | `/api/activity-notifications?category=reactions&page=1&size=20` | 本人赞和收藏通知 |
| GET | `/api/activity-notifications?category=follows&page=1&size=20` | 本人新增关注通知及当前关系 |
| POST | `/api/activity-notifications/{id}/read` | 幂等标记本人通知已读 |
| GET | `/api/users/{id}/follow` | 本人与目标用户的双向关系 |
| PUT / DELETE | `/api/users/{id}/follow` | 幂等关注或取消关注 |
| POST | `/api/properties/{id}/comments` | `{body, requestId, replyToCommentId?}` 评论或回复 |

非法分类、分页或自关注返回 400；不存在、下架内容或他人私有通知返回 404。关注双方按账号编号顺序加锁，重复关注只产生一条关系和一次通知。点赞、收藏、评论与通知共享房源写入事务；取消互动不删除历史通知。

## 数据安装

`infra/sql/create_social_notification_tables.sql` 新建 `user_follow`、`property_comment_reply`、`social_notification`，不改写原表。依赖已安装的房源互动、房源版本、账号及公开资料表。

`infra/scripts/InstallSocialSchema.java` 默认仅检查，显式 `install` 时只安装完整的缺失增量。固定连接本机 `127.0.0.1:13306/enjoy_rent`，凭据仅在内存读取，部分安装或不兼容结构拒绝覆盖。本机已检查、安装及验证，三表均为 `VERIFIED`；没有写入示例通知或改写既有记录，没有启动 HTTP 后端。后续互动产生新通知，未伪造历史互动通知。

其他环境部署新版服务前需执行该增量，并授予运行账号新增表的必要权限。原 `InstallPropertyPostSchema.java` 仅负责原三张互动表，不能代替本次增量。

## 验证与截图

后端相关 21 项测试通过：角色边界与 JWT 身份使用 MockMvc，8 项持久化测试使用随机独立 MySQL 库验证 SQL、并发、去重、回复、删除和历史关注状态。测试库已清理，未启动实际 HTTP 后端。前端类型检查、生产构建、22 项单元测试及全部 62 项电脑端浏览器测试通过；浏览器测试使用模拟 API，不记作真实 HTTP 联调。三类截图均已查看，核对固定布局、信息层级和四种关注状态。

截图来自实际桌面渲染，使用虚构记录和已有本地房源照片，没有写入业务库：

- [评论](designs/enjoy-rent-notifications-comments-desktop.png)
- [赞和收藏](designs/enjoy-rent-notifications-reactions-desktop.png)
- [新增关注](designs/enjoy-rent-notifications-follows-desktop.png)
