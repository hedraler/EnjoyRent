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

非法分类、分页或自关注返回 400。不存在、已下架的房源或他人私有通知返回 404。关注双方按账号编号顺序加锁，重复关注只产生一条关系和一次通知。取消互动后可以继续查阅历史通知。

## 三期互动事件

`app.phase3.enabled=true` 时，`app.phase3.social.actions` 指定切换到 Outbox 的动作，默认值为 `LIKE,FAVORITE,COMMENT,FOLLOW`，其中回复和删除评论归入 `COMMENT`。每次有效的房源变更在同一事务中修改关系或评论、递增统计版本，并登记 `PropertyInteraction`。事件固定房东及回复目标作者的账号 ID。新关注登记 `UserFollowed`，取关后重新关注会获得新的事件 ID。未切换的动作走原有同步通知和提交后缓存失效。

两个消费组独立订阅 `app.phase3.topic.social`，默认主题名为 `enjoy-rent-social-events`。通知组按事件收件人去重、排除操作者，按接收人与来源事件 ID 写入。历史通知按源事务时间排序，Broker 重投后保持原有 `read_at`。取消点赞、取消收藏和删除评论的事件只推进统计失效。失效组在 Redis 版本推进、本机 Caffeine 失效并发送 Pub/Sub 后确认消息，失败时等待重投。

| 用途 | 消费组配置 | 暂停该组 |
| --- | --- | --- |
| 互动收件箱 | `app.phase3.social.notifications.group` | `app.phase3.social.notifications.enabled=false` |
| 房源统计失效 | `app.phase3.social.invalidation.group` | `app.phase3.social.invalidation.enabled=false` |

已有通知库启用异步动作前执行一次 [来源事件键迁移](../infra/sql/migrate_social_notification_source.sql) 和 [三期通用 Outbox 迁移](../infra/sql/migrate_phase3_outbox.sql)。历史通知的来源键保留 NULL。新安装的 [互动表](../infra/sql/create_social_notification_tables.sql) 已包含来源键。

### 2026-12-03 虚拟机验收

两个独立的 Spring HTTP 实例在同一个测试 JVM 中运行。每个实例拥有自己的端口、Caffeine、Redis 连接及 Pub/Sub 订阅。三个中间件均在 `192.168.100.90`。只有 A 注册统计失效组，只有 B 注册互动通知组。测试用闩锁暂停 B 的通知处理，持续通过 HTTP 向 A 写入。两组均通过真实 RocketMQ 投递。[双实例测试](../backend/src/test/java/com/enjoyrent/infrastructure/cache/SocialEventsHttpIT.java)

| 场景 | 结果 |
| --- | --- |
| Outbox 插入失败后重复点赞 | 故障请求返回 5xx，点赞关系和统计版本同时回滚。移除故障后两次 PUT 均返回计数 1，只产生一个事件。 |
| 通知组暂停 | 收件箱 0 条。Redis 版本为 1，旧统计 Hash 已删除，两个节点的 Caffeine 版本均为 1。两端再读均返回计数 1，Redis 重新写入 likes=1。 |
| 已读后经 Broker 重发同一来源，再取消和重新点赞 | 已读时间与重发前精确相等。两次有效点赞各保留一条历史通知，两个来源 ID 不同。两次取消只扣一次计数。 |
| 评论与回复 | 同一 UUID 重试返回原评论 ID。跨房源或已删除父评论均返回 404。第三人回复租客时房东和租客各收 1 条。回复房东时只通知房东 1 次，租客回复自己的评论时也只通知房东。重复删除未多扣计数。 |
| 下架与历史 | 删除后的通知无正文。下架后本人收件箱仍有历史评论记录，每条均为不可访问，正文、房源标题和首图均为空。 |
| 关注历史 | 重复关注只产生一个事件。取关后历史通知显示当前已取关，再关注产生新通知。反向关注后两个方向的状态均为 true。 |

专项产生 14 条 SOCIAL 源事件、12 条互动通知，12 条均有关联来源。两组的随机主题路由及消费偏移清理后为 0，使用过的两座随机数据库均已删除。双节点用例 1/1 通过，用时 30.78 秒，原事务和二期缓存回归 10/10 通过，用时 26.09 秒。联合 Maven 结果为 11 项通过，0 项失败、错误或跳过。工作区日志为 `.local/social-phase3-final.log`。

在仓库根目录使用 JDK 21 和已配置的测试数据库凭据复现。以下用例会创建并回收独立的临时资源。

```powershell
mvn -o -f backend/pom.xml '-Dtest=PropertyPostPersistenceIT,SocialEventsHttpIT' '-Dtest.mysql.host=192.168.100.90' '-Dtest.redis.host=192.168.100.90' '-Dspring.data.redis.host=192.168.100.90' '-Dproperty.it.namesrv=192.168.100.90:9876' '-Dproperty.it.broker=192.168.100.90:10911' '-DargLine=-XX:ActiveProcessorCount=4' test
```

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
