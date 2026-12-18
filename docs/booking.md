# 推广、预约、成交与运营

第一版实现范围：个人房东直租，整租或分间，图文推广、合作报价、登录归因、模拟资金与必要运营。规则以confirmed-decisions.md为准。本文说明已编写代码的行为；最终执行证据另见验收记录，不能将未执行的真实HTTP/MQ测试视为通过。

## 租客订单

租客可在 `/orders` 办理看房、成交确认与租金支付。房源详情的预约入口保留房源和单元编号。业务通知的「在我的订单中查看」会打开来信关联的记录。

| 订单分类 | 页面定位 | 读取规则 |
| --- | --- | --- |
| 看房预约 | `/orders?kind=bookings&id=预约号` | `GET /api/bookings/calendar?month=YYYY-MM` 返回当前租客在上海时区该自然月内的所有预约，按看房时间和编号排列。房间和接待地址取自预约快照，付款后向租客显示详细地址。 |
| 成交意向 | `/orders?kind=intents&id=意向号` | `GET /api/intents?perspective=tenant&focusId=意向号` 定位到目标所在的截止时间分页。线下意向要求双方分别确认和上传本人凭证，线上意向可打开对应合同或首期账单。 |
| 租赁订单 | `/orders?kind=leases&id=合同号` 或 `/orders?kind=leases&billId=账单号` | `GET /api/me/rent-bills/{id}/contract` 按本人账单读取所属合同。时间条按实际账期展示，首次付款使用服务端抵扣资格和金额，已付账单显示实际抵扣和实付。 |

2026-12-02 在本机临时 MySQL 8.4.7、Redis 和 Edge 中完成了十张方案 B 桌面稿的真实 HTTP 验收。当时的共享开发主机连接超时。测试通过房源详情提交预约、由通知打开对应预约，并在同日 10:00 和 16:30 两笔不同房间的预约之间切换。支付后出现接待地址，重新生成的到场码与原码不同，提前取消后服务端记录全额退款。

线下意向提交双方凭证后进入 `REVIEW`。线上意向进入关联合同，由租客账号签署。服务端返回首期租金 318000 分、预约款抵扣 5000 分、实际支付 313000 分。刷新后首期为已支付，第二期随后支付 318000 分、抵扣 0 分。月历数据库用例另验证同月 12 笔、月界及其他租客隔离。

以下截图及文末房东双筛选截图为本机历史参考，未纳入源码副本。当前验收详见[真实预约、退款和工单](用户端页面验收.md#真实预约改约退款和工单)及[四角色交易](跨角色浏览器验收.md)。

| 1440 × 960 实装截图 | 办理页面 |
| --- | --- |
| [看房日历](designs/my-orders-suite/implemented-b/bookings.png) | [新建](designs/my-orders-suite/implemented-b/new-booking.png) · [付款](designs/my-orders-suite/implemented-b/deposit.png) · [到场码](designs/my-orders-suite/implemented-b/arrival.png) · [取消](designs/my-orders-suite/implemented-b/cancel.png) |
| [成交意向](designs/my-orders-suite/implemented-b/intents.png) | [提交本人凭证](designs/my-orders-suite/implemented-b/evidence.png) |
| [租金日程](designs/my-orders-suite/implemented-b/leases.png) | [签署合同](designs/my-orders-suite/implemented-b/sign.png) · [首期账单](designs/my-orders-suite/implemented-b/bill.png) |

[1280 × 900 的同日多笔预约](designs/my-orders-suite/implemented-b/bookings-1280.png)。在项目根目录运行以下命令可重拍截图。请先按[运行手册](runbook.md#验证和演示)准备隔离库与前端依赖，默认连接本机 MySQL 13306 和测试 Redis 16379。

```powershell
npm.cmd --prefix frontend-user run build
mvn.cmd -f backend/pom.xml '-Dtest=OrdersDesktopLiveIT' test
```

## 推广与来源

登录用户确认规则后申请CREATOR角色；不会同时得到OWNER或ADMIN。一次合作关联一个稳定出租对象，报价包含独立arrivalFen/dealFen、到期时间和UUID。房东接受/拒绝，改价必须撤销并重新申请。接受后保存0.6%费率及规则版本，两种奖励分别展示总额、服务费和实得；金额为整数分，逐笔四舍五入。

帖子可纯文字、图文，或附一个本人已生效合作卡片。只能引用本人PUBLIC_IMAGE。合作到期、撤销、帖子隐藏、房源下架、复核或出租后停止新推广。历史内容不会被用来绕过失效授权；创作者无权改房源或收租。

只有登录用户主动访问有效卡片才写promotion_touch。自我推广、同产权人关联账号和本人预约被后端拒绝。创建预约时固定同出租对象60天内最后有效来源，按created_at、id倒序；直接浏览不覆盖，后续点击也不改已有预约。接受前重检原授权和帖子，不偷换成新来源；已接受预约保留原合作和预算。

## 预约与独立50元

预约：REQUESTED → ACCEPTED → PAID → ARRIVED。房东接受前须距开始至少15分钟；接受事务内完整预留到场奖励、写15分钟payment_deadline及booking_outbox。预约内容保存不可变房源快照。客户端不能指定房东、产权人、创作者或实际付款金额。

预算采用保守保障：有到场报价的来源预约先完整预留，到场核验时若处于同租客同产权人30天去重窗口则释放，不超额发奖。资金不足会使接受、预留和发件箱整笔回滚。

50元通过独立booking_payment、deposit_transaction、deposit_entry记账，不进入推广钱包。每次模拟支付、退款、抵租或补偿保存一条流水和一条资金流向记录，金额固定为正数5000分。用户ID以十进制字符串存放，平台托管统一为PLATFORM_ESCROW；原流水及资金流向记录不允许UPDATE/DELETE。

| 动账类型 kind | from_id | to_id |
| --- | --- | --- |
| PAY | 租客用户ID字符串 | PLATFORM_ESCROW |
| REFUND | PLATFORM_ESCROW | 租客用户ID字符串 |
| RENT_CREDIT | PLATFORM_ESCROW | 房东用户ID字符串 |
| COMPENSATE | PLATFORM_ESCROW | 房东用户ID字符串 |

deposit_entry保留id、transaction_id，使用from_id、to_id、kind、amount_fen替代account_code、delta_fen。transaction_id唯一，每条流水最多一条资金流向记录；两表kind均为同样的MySQL ENUM，Java使用DepositMovementType枚举，联合外键保证父子类型一致。from_id/to_id包含平台标识，未建立用户外键，参与者由服务端根据预约确定。抵租记录房东为受益方，不表示额外收取首笔租金。现有API字段及kind字符串值保持兼容。

已有旧版分录库使用[显式迁移脚本](../infra/sql/migrate_deposit_entry_to_transfers.sql)，先备份并暂停预约款写入，核验旧分录完整且方向正确后合并；原记录保存在deposit_entry_legacy并继续禁止改删。具体步骤和失败处理见[运行说明](runbook.md#预约款资金流向迁移)。

付款入口仅demo且非prod注册：POST /api/demo/bookings/{id}/pay，仅原租客可用。重复支付不会重复入账。到期判断与付款使用同一预约锁，到期后付款拒绝；消息检查到已付款则保持有效。未付款超时EXPIRED并释放一次预算。

房东取消或租客提前至少2小时取消全退；临近租客取消进入REVIEW，保留资金待人工核查，不自动等同爽约。有效到场明确不租立即全退，7天仍未完成成交确认由补查退款。已退款后成交不再抵租。

## 到场、争议与奖励

已付款租客生成10分钟一次性高熵码，数据库仅存SHA-256摘要；新码使旧码失效。只有对应房东可核验。常规核验窗为开始前15分钟至开始后30分钟，超窗走人工核查，不能因为无扫码自动判责。

到场核验锁稳定verified_owner并维护tenant+verified_owner滚动30天窗口，跨房间、跨发布账号及创作者去重；首次有效到场开始窗口，自然到场也会占用窗口。取消或未到场不开始窗口。符合条件生成独立ARRIVAL_REWARD，条件确认后48小时异议期，无争议再模拟结算。

双方可提交到场解释；房东疑似爽约申报须经过30分钟宽限。进入核查继续冻结。管理员不能审查自身参与或受益的业务。判无故爽约须保留通知后48小时说明期，并提交管理员本人上传的独立核查凭证及具体结论；无扫码、单方说法或未回复本身均不触发自动判责。核实后50元全给房东，不给创作者和平台分成。

奖励争议进入DISPUTED，不会被补查自动结算。管理员核查通过重新保留48小时异议期；拒绝释放原预留。已结算奖励发生后续解约不会自动追回，须先有独立运营申诉结案，再使用管理员整笔冲正接口；新增相抵分录、返还净额及平台费，原结算和原流水保留。接收方可用余额不足则拒绝冲正，继续人工处理，不造负余额。

### 本人核对和版本约定（2026-12-16）

- 原租客调用 `GET /api/bookings/{id}/rewards`，响应只包括本次预约的 `id`、`bookingId`、`kind`、`status`、`eligibleAt`、`reversed`、`version`。无奖励时返回空数组。其他账号即使是管理员也不能用该路径代查，越权返回 404。房东与创作者分别使用本人视角或工作台读取自己的金额。
- 对具体一笔奖励提交 `POST /api/rewards/{id}/dispute`，携带最新 `version` 和非空 `reason`。相同账号在同一次冻结状态下重放相同理由只保留一条异议。异议与原预约的说明分开处理，单笔奖励异议不改变另一笔奖励。结算后从 `/reports` 进入申诉。
- 管理员调用 `POST /api/admin/rewards/{id}/review` 或 `POST /api/admin/rewards/{id}/reverse`，请求均含 `version`、`approve` 和核查依据 `reason`。冲正必须明确同意，且须已有该奖励的结案记录。旧版本首次办理返回 409，已成功冲正的重复请求不会新增账目。重审后新的截止时间和版本均应回读，旧到期消息不提前结算。
- 版本取该奖励最新一条只追加的 `operation_event` 编号，无事件时为 0。编号不保证连续。不能沿用预约版本，也不能由客户端推算。记录在锁内校验。后台的预约、意向、奖励和工单队列提供 `reviewBlocked` 表示当前处理人需回避。提交时服务端重新核实人员和产权关系。

## 成交意向与分间占用

房东确认意向时，查询同租客同出租对象、确认前最新创建且已有效到场预约，按创建时间和ID倒序固定。最新预约自然到场无来源，就不继承较早来源。跨对象没有自动继承入口，运营申诉保留人工处理依据。

意向DRAFT时另预留完整DEAL_REWARD，不抵扣任何到场奖励。24小时未齐备双方确认和必要私有凭证则EXPIRED释放成交预留；REVIEW或DISPUTED继续冻结。双方分别确认已签约、线下首笔租金已付并提交本人LEASE_EVIDENCE。对方看不到本人私有凭证ID；本人和管理员可读取，公开图片URL不能绕过授权。

待确认意向到期后，即使后台任务尚未把状态更新为 EXPIRED，也不能通过新提争议延长期限或转成线上邀请。任一方已经提交线下确认后不再接受新的线上邀请。已进入审核的记录保留争议权利。已发放成交奖励的预约不能在解约后重新占用同一笔成交预留，后续新有效预约需重新核对归属和可用预算。

管理员核实后ACTIVE：未退款预约款抵首租；已经退款保持REFUNDED，不再抵租。完整成交奖励另进入48小时异议期。ACTIVE占用只影响当前unit，不影响其他房间；下架/复核停止新预约。地址、房间编码/面积/名称等结构调整遇到有效预约或租赁会拒绝，普通内容调整仍保存新版本、下架重审，原预约保留快照。第一版出租模式创建后固定，不提供直接切换。

## RocketMQ与恢复

`booking_outbox` 与接受审计、预约状态和到场预算一起提交。提交后分别投递 `BOOKING_ACCEPTED` 普通通知和 `BOOKING_V1` 付款延时消息。前者用原接受审计 ID 去重，并用 `accept_notice_status` 跟踪 Broker 确认；后者沿用 `sent`，收到后按预约当前状态和原付款截止时间加锁复核。

默认每 30 秒补查待付款超时、待签约 24 小时、到场 7 天退款、奖励 48 小时、租金提醒和合同结束。每类每次最多 100 条，按本轮截止值、到期时间与编号继续读取。每个对象使用独立事务，失败记录保留到下一轮，进程重启从最早未完成项重新核验。停用账号恢复后再核对结算。以数据库时间为准。消息消费记录 MQ_TIMEOUT_CHECK，补查不会冒充真实 MQ 消费。

当前开发配置默认启用 MQ 异步通知。首次连接成功会恢复两类遗留任务。运行期间锁等待的有限重试耗尽或发送失败，可按原消息 Key 人工恢复。主题配置、增量迁移、回写证据和运维接口见[运行说明](runbook.md#预约接受通知和付款到期消息一期)。

## 运营与页面

新增/community、/bookings、/service。支持合作申请及接受、图文卡片、预约支付/核验/取消/说明、意向凭证审核、收益与异议、文字咨询、收藏、举报申诉、预约款历史、个人展示资料与管理员审计。界面使用真实API，文字按文本渲染，不执行用户HTML。

通知同业务事件事务写入；咨询按公开房源房东或帖子作者推导接收人，仅双方读取，UUID幂等发送。收藏不重新公开隐藏帖子。运营申诉只记录核查结果，实际退款、补偿、成交和冲正必须走对应领域状态机。自动操作以SYSTEM记录，不能冒用房东用户ID。operation_event只追加。

## 房东成交意向双筛选

房东在 `/owner/bookings?tab=intents` 按房源、租客或两者的交集筛选意向。两个浮窗在当前房东的候选列表中翻页并保留暂选项。「应用筛选」更新意向列表、笔数和详情，并回到第一页。「清空筛选」移除已选房源和租客。通知仍可通过 `?tab=intents&id=意向ID` 打开对应记录。

| GET 接口 | 参数及读取范围 |
| --- | --- |
| `/api/owner/workspace/intents/property-options` | 当前房东的所有房源，含草稿、下架、无预约。按房源 ID 跨单元聚合，以最近一次预约状态变化时间降序、房源 ID 降序排列，无预约排末尾。支持搜索小区、房源标题、地址或编号。 |
| `/api/owner/workspace/intents/tenant-options` | 当前或历史成交意向中的租客，每人一项。按双方以房东与个人身份实际发送的最后一条消息排序，返回展示名、用户 ID 和 `activityAt`。无此类消息的租客排末尾，按最近意向创建时间、租客 ID 降序。新会话下的取时规则见下文。 |
| `/api/intents?perspective=owner` | 可传 `propertyId`、`tenantUserId`、`keyword`、`page`、`size`。服务端按登录房东校验归属，明细和计数共用筛选条件与同一数据库读快照。合法空交集返回 200 和零条记录。 |

浮窗首次请求只发送 `page` 和 `size`，接口返回 `snapshotToken`、`total` 和打开时的 `scopeTotal`。续页携带原令牌。Redis 保留该账号与浮窗类型的快照 5 分钟。快照失效返回 410，页面提示重新打开，已应用的条件仍保留。接口原有可选关键词参数继续兼容其他调用方。

### 双筛选使用新会话结构

方案 A「双方确认对照」有两个独立的居中单选浮窗。房源的排序依据是预约状态变动，租客的排序依据是双方最近聊天。房源咨询和推广合作可以共用会话，发送消息只需选定会话并输入正文。身份归属见[当前会话与工作区](conversations-websocket.md#当前会话与工作区)。

1. **选择房源。** 从登录房东名下的全部房源开始，按房源 ID 汇总所有出租单元、所有预约。每套取 `booking.status_changed_at` 最新的一笔预约，同一时刻取预约 ID 较大的一笔用于显示状态。房源间按该时间、房源 ID 降序，无预约房源排在最后。新建预约、接受、付款、核验到场，以及实际进入取消、超时或核查等状态均可更新时间。重发到场码、修改房源标题或在同一状态补充说明只影响各自业务记录。
2. **选择租客。** 从当前房东的 `lease_intent` 按 `tenant_user_id` 去重，包含历史意向。按会话的两组「账号、身份」匹配当前房东的 `OWNER` 端和该租客的 `PERSONAL` 端，兼容房东账号在 `user_low` 或 `user_high` 的两种排列。租客即使兼任创作者，也凭这段意向关系进入候选。
3. **最近聊天。** 从已确认归属的会话中取该房东 `OWNER` 端或该租客 `PERSONAL` 端发送的真实消息，包含普通文字、分享卡片和附言。按租客分组，以 `created_at DESC, id DESC` 取最近一条，并以相同顺序排列租客。来源字段不参与计算。仅打开业务入口没有消息时间。反向身份的会话不参与当前房东排序。没有匹配消息的意向租客仍可选择，列为“暂无聊天记录”。
4. **应用筛选。** 两个浮窗都从当前房东的完整候选开始。点击「应用筛选」后，主列表在登录房东的范围内按所选 `booking.property_id` 和 `lease_intent.tenant_user_id` 取交集。明细及总数使用同一读快照，回到第 1 页。合法组合没有匹配时返回 HTTP 200、`items=[]`、`total=0`，同步清空原详情。移除一个条件后按另一个继续查。其他房东独有的筛选对象返回 404，候选接口按登录账号校验房东权限。

例如，租客 A 先咨询 B 的两套房，11:00 又在同一会话向 B 谈推广。A 在 B 的租客浮窗出现一次，显示 11:00。B 改以个人身份向房东 A 发消息，B 的租客浮窗仍显示 11:00。应用某个房源条件后，主列表按房源和租客的交集查询。

会话迁移后，租客候选按双方登记的会话身份读取。租客快照键使用独立版本段，有效期为 5 分钟。旧令牌返回 410，重开浮窗即可看到最新顺序。[候选查询](../backend/src/main/java/com/enjoyrent/owner/workspace/OwnerIntentOptions.java) · [聊天迁移](../infra/sql/migrate_conversation_scopes.sql)

2026-12-03 已在新结构上回归两套房的消息归并、同一会话的合作消息与闲聊、反向房东身份、房东直接回复，以及有意向但没有聊天记录的候选。Edge 在 1440 和 1280 两种宽度完成筛选、分页、取消与通知深链操作。[造数与核对](../backend/src/test/java/com/enjoyrent/booking/OwnerIntentFilterScenario.java) · [浏览器流程](../frontend-user/e2e/owner-intent-filters-live.mjs)

### 数据库迁移

已有库在新版后端启用前执行一次增量脚本。脚本为 `booking` 增加 `status_changed_at`、排序索引和两个触发器。新预约使用创建时间，之后只在预约状态转换时更新时间。历史记录使用可核实的状态审计、实付或核验到场时间，证据不足时保留创建时间。重复补充说明、核查消息和到场码签发均不用于推断变动时间。新建库的初始化脚本已包含相同结构。[增量脚本](../infra/sql/migrate_owner_intent_filters.sql)

### 2026-12-03 隔离验收

本节记录原会话结构下的双筛选验收。当时使用 Spring Boot、独立主机上的 MySQL 与 Redis、Edge 和实际登录接口。测试创建随机数据库和 Redis 命名空间，退出后清理。共享开发库未执行此次增量迁移。

| 核对项 | 实测结果 |
| --- | --- |
| 条件与授权 | 当前房东 7 套房源、6 位候选租客、7 笔意向。单筛房源和单筛租客各得 2 笔，交集 1 笔，另一合法组合 0 笔。其他房东的筛选对象返回 404，租客身份访问候选接口返回 403，跨账号或跨浮窗类型的快照令牌返回 410。 |
| 时间与翻页 | 两个房间归入同一套房源。新预约、接受和付款更新排序时间。修改房源标题、签发到场码和重复付款均保持时间。跨会话聊天去重，同时间按消息 ID 排列。测试覆盖历史意向、无预约房源、无聊天租客及反向身份的会话。新增预约或消息后，已有快照续页顺序一致，重新打开可见新顺序。 |
| 页面 | 在 1440 × 960 和 1280 × 900 核对左右分栏及横向溢出。两种选择顺序、暂选后跨页应用、取消、Esc、移除单项、空结果恢复、清空和通知深链均通过。 |
| 回归 | Maven 的真实端到端场景及工作流接口测试共 13 项通过，房东工作台与接待预约 Playwright 回归 20 项通过，前端单元测试 24 项通过，生产构建成功。 |

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。截图保存在 `.local/owner-intents-*.png`。[九个流程状态及 1280 桌面截图](designs/owner-intents/filters-a/implemented)

```powershell
npm.cmd --prefix frontend-user run build
npm.cmd --prefix frontend-user test
npm.cmd --prefix frontend-user run test:e2e -- e2e/owner-reception.spec.ts e2e/owner-workspace.spec.ts
mvn.cmd -f backend/pom.xml '-Dtest=OrdersDesktopLiveIT#ownerFiltersIntentsInDesktopBrowser,WorkflowWebTest' test
```

## 接口分组

所有私有API使用Bearer JWT。业务响应统一使用ApiResponse，错误保留400/401/403/404/409等HTTP语义。列表默认page=1、size=10，最大50。

| 分组 | 主要路径 | 权限 |
| --- | --- | --- |
| 创作者申请 | POST /api/me/creator-enrollment | 登录用户提交署名和作品并确认规则，管理员通过后授予 CREATOR。[申请与审核流程](creator-role.md#创作者准入规则) |
| 合作 | GET/POST /api/cooperations；/{id}/decision、/revoke | 报价CREATOR；决定对应OWNER；撤销双方 |
| 社区 | GET/POST /api/posts；/{id}/touch、/hide | GET匿名；发布/来源登录；隐藏作者或ADMIN |
| 出租状态 | GET /api/properties/{id}/availability | 当前公开版本匿名可读 |
| 预约 | GET/POST /api/bookings；/{id}；/accept、/cancel、/arrival-code、/verify、/not-renting、/explanations | 当事人对应操作，创作者只读固定归属摘要 |
| 模拟预约款 | POST /api/demo/bookings/{id}/pay | 仅demo且非prod原租客 |
| 意向 | POST /api/bookings/{id}/intent；GET /api/intents、/{id}；/confirm、/cancel、/dispute | 原房东创建，双方各自确认 |
| 奖励 | GET /api/rewards、GET /api/bookings/{id}/rewards、POST /api/rewards/{id}/dispute | 房东与创作者按本人身份查询，原租客按预约读取简要状态并提出异议 |
| 后台 | POST /api/admin/bookings/{id}/review；/intents/{id}/review、/end；/rewards/{id}/review、/reverse | 无利益关系ADMIN |
| 联系 | /api/conversations、/{id}/messages；/api/notifications、/{id}/read | 本人/会话双方 |
| 运营 | /api/favorites；/api/support-cases；/api/admin/support-cases/{id}/resolve；/api/admin/operation-events | 本人或无利益关系ADMIN |
| 资料与预约款 | GET/PUT /api/profile；GET /api/deposit-transactions | 本人，预约款双方及ADMIN |

生产支付、提现、自动身份核验、在线电子签约、复杂聊天、自动判责和自动债务追偿均未提供。本地可验收第一版不等于已经完成公网部署或具备真实资金运营条件。
