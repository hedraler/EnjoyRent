# 推广、预约、成交与运营

第一版实现范围：个人房东直租，整租或分间，图文推广、合作报价、登录归因、模拟资金与必要运营。规则以confirmed-decisions.md为准。本文说明已编写代码的行为；最终执行证据另见验收记录，不能将未执行的真实HTTP/MQ测试视为通过。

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

## 成交意向与分间占用

房东确认意向时，查询同租客同出租对象、确认前最新创建且已有效到场预约，按创建时间和ID倒序固定。最新预约自然到场无来源，就不继承较早来源。跨对象没有自动继承入口，运营申诉保留人工处理依据。

意向DRAFT时另预留完整DEAL_REWARD，不抵扣任何到场奖励。24小时未齐备双方确认和必要私有凭证则EXPIRED释放成交预留；REVIEW或DISPUTED继续冻结。双方分别确认已签约、线下首笔租金已付并提交本人LEASE_EVIDENCE。对方看不到本人私有凭证ID；本人和管理员可读取，公开图片URL不能绕过授权。

管理员核实后ACTIVE：未退款预约款抵首租；已经退款保持REFUNDED，不再抵租。完整成交奖励另进入48小时异议期。ACTIVE占用只影响当前unit，不影响其他房间；下架/复核停止新预约。地址、房间编码/面积/名称等结构调整遇到有效预约或租赁会拒绝，普通内容调整仍保存新版本、下架重审，原预约保留快照。第一版出租模式创建后固定，不提供直接切换。

## RocketMQ与恢复

booking_outbox与接受事务一并提交，发送确认SEND_OK后标记sent。发送后宕机可能重复投递，消费只按bookingId重查MySQL状态；检查及释放同事务。发送失败保留重试，不将发送成功等同业务成功。消息使用BOOKING_V1专用Tag，与历史演示消息区分。

每30秒有界补查待付款超时、待签约24小时、到场7天退款和奖励48小时；每个对象独立事务，单条失败留待重试。业务以数据库截止时间为准，不能仅依赖消息是否及时送达。消息消费记录MQ_TIMEOUT_CHECK，补查不会冒充真实MQ消费。

开发默认MQ客户端关闭，明确配置BOOKING_MQ_ENABLED=true启用；prod启用MQ。NameServer、Topic与Group前缀可用环境变量配置，主题必须提前创建为DELAY类型。所有后端启动仍须先获用户批准。独立验收使用独立随机主题并关闭补查，以证明关单由真实Broker投递触发。

## 运营与页面

新增/community、/bookings、/service。支持合作申请及接受、图文卡片、预约支付/核验/取消/说明、意向凭证审核、收益与异议、文字咨询、收藏、举报申诉、预约款历史、个人展示资料与管理员审计。界面使用真实API，文字按文本渲染，不执行用户HTML。

通知同业务事件事务写入；咨询按公开房源房东或帖子作者推导接收人，仅双方读取，UUID幂等发送。收藏不重新公开隐藏帖子。运营申诉只记录核查结果，实际退款、补偿、成交和冲正必须走对应领域状态机。自动操作以SYSTEM记录，不能冒用房东用户ID。operation_event只追加。

## 接口分组

所有私有API使用Bearer JWT。业务响应统一使用ApiResponse，错误保留400/401/403/404/409等HTTP语义。列表默认page=1、size=10，最大50。

| 分组 | 主要路径 | 权限 |
| --- | --- | --- |
| 创作者开通 | POST /api/me/creator-enrollment | 本人登录，确认规则，不要求预先拥有CREATOR |
| 合作 | GET/POST /api/cooperations；/{id}/decision、/revoke | 报价CREATOR；决定对应OWNER；撤销双方 |
| 社区 | GET/POST /api/posts；/{id}/touch、/hide | GET匿名；发布/来源登录；隐藏作者或ADMIN |
| 出租状态 | GET /api/properties/{id}/availability | 当前公开版本匿名可读 |
| 预约 | GET/POST /api/bookings；/{id}；/accept、/cancel、/arrival-code、/verify、/not-renting、/explanations | 当事人对应操作，创作者只读固定归属摘要 |
| 模拟预约款 | POST /api/demo/bookings/{id}/pay | 仅demo且非prod原租客 |
| 意向 | POST /api/bookings/{id}/intent；GET /api/intents、/{id}；/confirm、/cancel、/dispute | 原房东创建，双方各自确认 |
| 奖励 | GET /api/rewards；POST /{id}/dispute | 支付方/受益方，异议也可由原租客提出 |
| 后台 | POST /api/admin/bookings/{id}/review；/intents/{id}/review、/end；/rewards/{id}/review、/reverse | 无利益关系ADMIN |
| 联系 | /api/conversations、/{id}/messages；/api/notifications、/{id}/read | 本人/会话双方 |
| 运营 | /api/favorites；/api/support-cases；/api/admin/support-cases/{id}/resolve；/api/admin/operation-events | 本人或无利益关系ADMIN |
| 资料与预约款 | GET/PUT /api/profile；GET /api/deposit-transactions | 本人，预约款双方及ADMIN |

生产支付、提现、自动身份核验、在线电子签约、复杂聊天、自动判责和自动债务追偿均未提供。本地可验收第一版不等于已经完成公网部署或具备真实资金运营条件。
