# 一对一咨询 WebSocket

## 当前会话与工作区

截至 2026-12-03，会话由两端的账号和聊天身份共同确定。`TENANT` 和 `CREATOR` 共用 `PERSONAL`，房东使用 `OWNER`。数据库将账号由小到大排序，身份随其所属账号一起排序。`UNIQUE(user_low,low_scope,user_high,high_scope)` 处理并发发起。约束演变可查[会话身份增量](../infra/sql/migrate_conversation_scopes.sql)，当前建库按[初始化指南](数据库初始化与恢复指南.md)执行。

| 入口 | 发起方与对方 | 打开后的来源 |
| --- | --- | --- |
| 个人主页 | 当前工作区 → 对方个人 | 普通聊天 |
| 帖子详情联系作者 | 当前工作区 → 作者个人 | `POST` 和帖子 ID |
| 咨询房东 | 个人 → 该房源房东 | `PROPERTY` 和房源 ID |
| 推广合作详情 | 合作记录中的房东 ↔ 该记录中的创作者个人 | `COOPERATION` 和合作 ID |
| 回复、分享、旧链接 | 使用会话已登记的两端 | 直接发送正文 |

HTTP 请求通过 `X-Chat-Workspace` 传 `TENANT`、`CREATOR`、`OWNER` 或 `PERSONAL`，省略时使用个人身份。服务端校验登录和工作区资格，再按本人所在端的账号和身份访问会话。会话响应的 `self`、`other` 都包含 `userId`、`chatScope`、`hasCreatorRole`、`hasOwnerRole`。角色标志读取 `user_role`，两项可以同时为真。已核实的旧 ID 返回正式会话的 `id`。无权访问会话返回 404，缺少工作区资格返回 403。

| HTTP 接口 | 行为 |
| --- | --- |
| `POST /api/conversations` | 服务端由 `contextType` 和 `contextId` 解析对方。登记来源，返回会话、可用来源和未读状态。 |
| `GET /api/conversations`、`GET /api/conversations/{id}` | 返回本工作区列表或深链详情。详情包含 `contexts`。 |
| `GET /api/conversations/{id}/messages`、`POST /api/conversations/{id}/messages` | 分页查询或提交文字。文字发送仅需 `body`、`requestId`。 |
| `GET /api/me/unread-counts`、`POST /api/me/conversations/{id}/read` | 消息角标按未读会话计数。四期启用后，包括尚未生成通知的已提交消息。可传 `{"throughMessageId":123}` 标读到本会话该条消息，未传时沿用标读整条会话的行为。 |
| `GET /api/me/share-recipients`、`POST /api/posts/{id}/shares` | 按本工作区会话选择目标，传 `conversationIds`。见[帖子分享](#帖子分享消息2026-11-25)。 |

消息页为 `/messages`、`/creator/messages`、`/owner/messages`，均支持 `?conversation={id}`。房源、帖子和推广合作入口负责找到参与双方，打开时只登记会话来源。进入聊天后直接输入正文即可发送。新留言、分享卡片和附言均不绑定业务来源，卡片继续保存所分享的帖子 ID。迁移前已经明确的来源可在历史消息中查看。草稿及未确认的发送按账号、聊天身份和会话保存在内存中，退出账号后清理。

默认在本应用实例提交事务后推送。启用 `PHASE4_ENABLED` 后，由独立 RocketMQ 消费组经 Redis 向各实例分发引用。在线连接按本方账号和聊天身份接收，`CONVERSATION_READ` 只唤醒读者同身份的页面。房东身份收到私信时，另向其租客端提示查看房东工作台。租客和创作者身份共用个人聊天。见[四期验收及启用说明](phase4-verification.md)。

## MySQL 8 升级

新库直接使用最新初始化结构。若 `conversation` 仍有旧的 `context_type` 列，先完成以下身份迁移。已有 `low_scope` 和 `high_scope`、且身份迁移已完成的库直接进入下方的合并目标回填步骤。

1. 备份并记录消息、分享明细、聊天通知及已读时间，检查 `SHOW CREATE TABLE conversation`。若仍是原始 `conversation_chk_2`，先执行旧版主页私信升级，使上下文约束名为 `chk_conversation_context`。[原始约束升级](../infra/sql/migrate_user_conversation_context.sql)
2. 有能证明整条旧会话两端身份的历史凭据时，预先创建 `conversation_scope_evidence`，按低位和高位账号填写身份与可追查的凭据引用。其余记录留给迁移分类。[准备证据表](../infra/sql/prepare_chat_scope_evidence.sql)
3. 暂停旧版会话、消息、分享和通知已读写入，将旧版意向候选查询移出流量。在同一个 MySQL 客户端连接选中目标库，从项目根目录执行 `SOURCE infra/sql/migrate_conversation_scopes.sql`。数据归并在一个事务中完成，前后 DDL 由 MySQL 隐式提交。遇错停止发布，按备份恢复完整旧结构后再演练。[正式迁移](../infra/sql/migrate_conversation_scopes.sql)
4. 对照备份逐项比对消息 ID、正文、时间、分享卡片和附言 ID、通知 ID 和 `read_at`。新版房东意向租客候选使用独立快照键，原浮窗令牌失效后重开。[房东筛选](booking.md)

已完成身份迁移的库从这里继续。先核对旧映射中待核记录和人工凭据，再执行[会话合并目标回填](../infra/sql/migrate_conversation_merge_targets.sql)。已经合并到其他会话的旧行在 `conversation.merged_into_id` 中保存目标 ID。普通会话和身份待核的旧行该列均为空。后端在目标会话上校验双方身份，待核记录仍不可访问。

所有后端实例切换到读取新列的版本后，执行[删除旧映射和证据表](../infra/sql/drop_legacy_chat_tables.sql)。以下查询适用于切换后的库。

```sql
SHOW INDEX FROM conversation;
SHOW INDEX FROM post_share_recipient;
SELECT id, merged_into_id FROM conversation WHERE merged_into_id IS NOT NULL ORDER BY id;
SELECT id FROM conversation WHERE legacy_only AND merged_into_id IS NULL ORDER BY id;
SELECT COUNT(*) AS messages FROM consultation_message;
SELECT COUNT(*) AS shares FROM post_share_recipient;
SELECT COUNT(*) AS notices, COUNT(read_at) AS read_notices
FROM notification WHERE subject_type='CONVERSATION';
```

## 电脑端消息界面（2026-11-24）

沿用全站唯一固定侧栏，中间为会话列表，右侧为聊天记录。消息页采用全高会话布局，以联系人标题替代常规页面的顶部房源搜索。列表与聊天分别滚动，双方头像、联系人标题及底部输入区保持各自布局；本人气泡采用松石绿，对方使用浅灰。头像继续使用昵称首字，不请求第三方图片。

暂不提供表情面板、贴纸或独立图片上传消息。帖子分享卡片可展示帖子首图，另见下方分享协议。输入框右侧为「发送」文字与纸飞机线框图标；空白输入、历史加载中和连接未就绪时禁用发送。支持 Enter 发送、Shift+Enter 换行，输入法选字确认不触发发送。切换联系人时分别保留未发草稿；连接恢复及新消息不抢走输入焦点，阅读旧消息时提供查看最新入口。

`GET /api/conversations` 在原参与人限制下，增加 `otherDisplayName`、`lastMessage`、`lastMessageAt`，按最近留言排序；昵称仅来自公开资料或账号展示名，摘要仅来自本人参与的对应会话。不新增表、不写业务数据。旧客户端仍能使用原 `id`、`otherUserId`、`contextType`、`contextId`；前端兼容缺少摘要的旧响应。

界面截图：[电脑端消息页](designs/enjoy-rent-messages-desktop.png)，1440 × 960，来自实际渲染与虚构测试记录。现有服务栏目及通知页继续可用。没有恢复手机端代码或启动实际后端。

本轮类型检查、生产构建、22 项前端单元测试、全部 68 项电脑端浏览器测试和 11 项后端相关测试通过。后端覆盖参与人摘要隔离、最近留言排序和既有消息事务；隔离数据库已清理。最终截图已查看，确认纸飞机图标、发送文字、固定标题和输入区；浏览器使用模拟 HTTP/WebSocket，未进行真实后端联调。

## 连接与权限

### 客户端首次导航和整页恢复

- 路由守卫完成后才按 `PERSONAL`、`OWNER` 或 `CREATOR` 读取未读和发起鉴权。登录页等待目标路由。消息页管理当前会话的连接，其他路由由应用外层订阅，避免直达房东或创作者页面时临时建立个人连接。
- 单页内离开时关闭原订阅。整页跳转在 `beforeunload` 尝试以 1000 关闭空闲连接，让浏览器有时间收取服务端的关闭帧。已取消的导航、等待发送确认中的连接继续保留到 `pagehide`。如果浏览器取消跳转，没有触发 `pagehide`，5 秒后尝试按原身份重连。该定时器只用于恢复，消息仍由 WebSocket 推送。
- `pagehide` 取消定时器并停止连接，`pageshow` 恢复前重新核对原账号，重复显示不重复订阅。上一次连接发出的刷新请求迟到时不能覆盖此轮订阅。已卸载的组件不再监听这些事件。页面被强制终止时不能保证执行离开事件，消息以服务端已持久化的记录为准。
- `frontend-user/e2e/windows-conversation-live.mjs` 在真实浏览器中核对每次导航的连接数、首条鉴权结果和工作区，只保留计数与状态。未读、草稿、历史恢复和跨账号收发另有自动化检查。

浏览器连接同源 `/ws/conversations`，首帧携带 Access Token 和当前工作区。服务端使用 `JwtDecoder` 和 `JwtUserConverter` 检查凭证、撤销状态及当前角色。工作区不可用时关闭码为 4004。登录撤销使用 4003，访问凭证失效使用 4001。Refresh Token 只用于现有 HTTP 刷新接口。

```json
{"type":"AUTH","accessToken":"实际 Access Token","workspace":"OWNER"}
```

收到`AUTHENTICATED`后可以发送留言。服务端从连接身份取得发送人，从数据库会话关系取得接收人。同一用户最多八个连接，当前实例最多512个连接。未鉴权十秒、心跳失联六十秒会被关闭。文本帧上限8192字节，留言最多1000字符。

后端在每次发送、私密推送和周期连接检查时重新核验身份。Access Token到期关闭码为4001，前端复用跨标签页刷新协调后重连。登录撤销关闭码为4003，清理对应登录。网络错误指数退避重连，等待从一秒逐步增加到十五秒。

开发允许来源在`app.conversations.allowed-origins`配置，默认仅本机5173和4173。`WS_ALLOWED_ORIGINS`可覆盖为逗号分隔的明确来源，禁止通配符。prod默认使用同源规则。经过HTTPS终止代理时，将`WS_ALLOWED_ORIGINS`设为浏览器实际访问的HTTPS来源。Vite已代理`/ws`，Nginx示例已配置协议升级与75秒读取超时。

## 发送与推送

客户端通过连接提交稳定UUID和文字。失败重试复用原UUID、会话ID和正文，后端唯一约束和会话锁防止重复保存。

```json
{"type":"SEND_MESSAGE","conversationId":7,"requestId":"10000000-0000-4000-8000-000000000001","body":"明天下午方便看房吗？"}
```

服务端输出统一`ApiResponse`，`data`包含事件类型、请求UUID、会话ID和持久化消息。类型包括`AUTHENTICATED`、`MESSAGE_ACK`、`NEW_MESSAGE`、`CONVERSATION_CREATED`、`CONVERSATION_READ`、`PONG`和`ERROR`。

```json
{
  "code":0,
  "message":"成功",
  "data":{
    "type":"MESSAGE_ACK",
    "requestId":"10000000-0000-4000-8000-000000000001",
    "conversationId":7,
    "message":{"id":10,"senderUserId":42,"body":"明天下午方便看房吗？","createdAt":"2026-11-23T08:00:00Z"}
  }
}
```

单实例旧模式在写留言的事务内写通知。四期模式在同一事务内写留言与 `MessageStored`，提交后分别生成通知和在线推送。`MESSAGE_ACK` 表示留言已保存。事件可重投，通知按收件人、类型和消息 ID 去重，客户端按消息 ID 合并。回滚不会推送。

客户端每20秒发送`{"type":"PING"}`，服务端返回`PONG`。重连期间沿用原UUID重发仍在等待的消息。超过15秒未确认时保留消息和重试按钮。确认和推送可以先后到达，前端按消息ID去重。

错误使用40001、40101、40103、40401、40901、50301等业务错误码。错误的`data.type`为`ERROR`，可解析的发送请求带回原请求UUID。WebSocket升级后的业务错误通过文本帧传递。

## 历史和恢复

HTTP会话创建、会话列表和分页历史查询继续使用现有API，前端聊天输入框的文字留言通过WebSocket发送；帖子分享及其独立附言通过下方HTTP批次接口提交。旧HTTP文字发送端点暂保留兼容既有调用者。WebSocket独立于OpenAPI的HTTP操作，Apifox可用WebSocket调试单独连接并按上述顺序发送指令。

连接建立或重连成功后补查会话与当前对话的最新一页。实时事件直接更新页面，不周期请求消息接口。查看历史页时保留当前内容，显示查看最新留言的入口。后台更新和迟到响应不会清空当前草稿或覆盖另一会话。

每个实例只持有本机连接。四期推送消费者广播引用，各节点重读 MySQL 并复核权限。Redis 重新订阅后广播 `SYNC_REQUIRED`，客户端重新查询当前工作区。租客端的 `INBOX_UPDATED` 只提示刷新收件箱，不携带私信或会话号。WebSocket 重连同样从 MySQL 补读，未发送草稿保留。推送队列满时会关闭受影响的连接以便恢复。

## 帖子分享消息（2026-11-25）

`POST /api/posts/{id}/shares` 将帖子卡片与可选附言保存为两条独立消息，整批成功后沿用 `NEW_MESSAGE` 向双方推送。该请求使用 HTTP 响应确认整批结果，不发送新的 WebSocket 指令。请求示例见[接口清单](apifox/导入说明.md#接口清单)，下架后的卡片可见性见[真实社区验收](用户端页面验收.md#真实社区和-websocket)。

历史和实时 `message` 新增 `kind` 与可空 `sharedPost`。原四个字段继续保留，旧文字消息为 `kind=TEXT`、`sharedPost=null`。帖子示例：

```json
{
  "id": 100,
  "senderUserId": 42,
  "body": "分享了一个帖子",
  "createdAt": "2026-11-25T08:00:00Z",
  "kind": "POST_SHARE",
  "sharedPost": {
    "postId": 5,
    "available": true,
    "title": "在杭州，找到一个有阳光的家",
    "body": "搬来杭州的第三个月，终于拥有了一个能晒到太阳的小客厅。",
    "photoFileId": 11,
    "authorUserId": 99,
    "authorUsername": "住在阳光里"
  }
}
```

没有图片时 `photoFileId=null`，前端展示截断的正文及作者；帖子隐藏或作者停用后，历史卡片返回 `available=false` 并清空内容和作者信息。客户端不能通过普通 `SEND_MESSAGE` 构造卡片，也不能将卡片的消息UUID复用于文字消息。

## 2026-12-03 验收与复现

表格记录 2026-12-03 在旧测试环境中的结果。按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。集成测试启动一台 Spring Boot 实例，连接本机 MySQL 和独立测试 Redis。测试创建随机库、Redis 键命名空间和临时账号，结束后清理。真实页面验收会加载前端构建，`test:e2e` 单独覆盖模拟接口场景。

```powershell
npm.cmd --prefix frontend-user run build
npm.cmd --prefix frontend-user test
npm.cmd --prefix frontend-user run test:e2e -- messages.spec.ts post-share.spec.ts user-home.spec.ts

$chatTests = @(
  'ConversationMigrationIT', 'PostSharePersistenceIT', 'UserHomePersistenceIT',
  'OrdersDesktopLiveIT#scopedChatThroughHttpWebSocketAndBrowser+ownerFiltersIntentsInDesktopBrowser',
  'SupportMessageTransactionTest', 'ConversationWebSocketHandlerTest', 'PostShareWebTest',
  'UserHomeWebTest', 'UserHubWebTest',
  'WorkflowPersistenceIT#conversationsAndNotificationsArePrivate+userHubAndPerspectivesStayPersonal+conversationSummariesArePrivateAndSorted'
) -join ','
mvn.cmd -f backend/pom.xml "-Dtest=$chatTests" test
```

| 实测项 | 核对方法 |
| --- | --- |
| 双向发起、角色与来源 | 两个同时持有三种角色的账号并发打开个人主页，再分别从两套房源、合作及反向房源进入。对比正式 ID、双方资格、会话入口和分页历史。移除一个账号的创作者资格后重新读取原会话。 |
| 在线推送、未读、重试 | 两个账号各打开租客、创作者和房东连接。匹配的连接收到消息与标读事件，另一身份的连接继续响应心跳。重连和 HTTP 重试使用同一 UUID。切换身份访问深链、历史、标读和分享均经过服务端校验。 |
| 分享 | 同一批次选中同一联系人的个人与房东会话，同时提交并重试。两个目标各收到一张卡片和一条附言。另测从曾经咨询房源的会话分享帖子，核对卡片引用的 `sharedPost.postId` 和卡片、附言均为空的业务来源。 |
| 实际页面 | Edge 在 1440 × 960 打开真实出租单元，直接发送文字并核对 WebSocket 帧和数据库记录，进入对方主页、返回草稿、从创作者和房东报价详情进入同一会话，切换工作区并刷新。页面回归另外覆盖失去响应时重试、分享选择器的身份标识及多选。 |
| 迁移 | 在升级前的真实表结构造数，先运行早期主页约束升级，再执行正式身份迁移。逐行比对消息、卡片、附言、通知及其读时刻。分别用两端正确和错误的身份读取旧 ID。 |

最终运行通过 35 项后端测试、26 项前端单元测试、17 项桌面浏览器回归及前端生产构建。上述后端测试包含真实 HTTP、WebSocket、Edge 和迁移验证。实装截图由真实页面用例写入项目的 `.local/scoped-chat-live.png`。数据库迁移只在随机隔离库中演练。

该次隔离联调中，个人对个人的正式会话为 `11`，A 个人对 B 房东为 `9`，B 个人对 A 房东为 `15`。这是本次测试库生成的编号。六条在线连接通过定向推送和已读同步检查。两个分享目标共落库四条独立消息。浏览器发送帧只带指令类型、会话 ID、正文及请求 UUID。主库核对这两个账号之间新写的每条文字、卡片和附言，业务来源全部为空。

房东意向回归包含同一会话内较早的看房留言、较晚的合作留言和最后的普通闲聊。接口返回最后一次闲聊的时间，后续房东发送普通回复后，重新打开浮窗可见顺序变化。旧浮窗翻页保持原顺序，反向身份的聊天不参与排序。

迁移样本共有 7 条旧会话。4 条有证据的旧记录归并为 2 条正式会话，另 3 条保留待核。9 条消息的主键、正文、UUID、发送人和创建时间逐项一致。2 条分享明细的卡片及附言主键一致，5 条通知的已读时刻和空值一致。原来有未读的两条旧会话归并后，未读会话数从 2 降到 1。另以一组双方均为 `OWNER` 的记录验证了数据库约束和两端访问。

真实场景与迁移断言见[HTTP、WebSocket 和 Edge 验收](../frontend-user/e2e/scoped-chat-live.mjs)、[测试数据及角色变化](../backend/src/test/java/com/enjoyrent/booking/ScopedChatScenario.java)和[迁移回归](../backend/src/test/java/com/enjoyrent/support/ConversationMigrationIT.java)。
