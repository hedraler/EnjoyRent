# 创作者工作台

本页保留 11 月的实现记录。`designs/` 下的旧稿和截图仅供本机历史参考，新目录不包含这些文件。当前验收见[创作者表格与操作入口](用户端页面验收.md#创作者的表格日期与操作入口)，浏览器复现见[用户端验收步骤](用户端页面验收.md#在-windows-上复跑)。

2026-11-26，依据 [HTML 设计稿](designs/enjoy-rent-creator-workspace.html) 实现电脑端工作台。具有 `CREATOR` 的账号从用户端“更多 → 创作者工作台”进入时，在新标签页打开 `/creator`，原用户端页面保留。链接使用 `rel=noopener`。未开通账号仍显示“申请成为创作者”，沿用原申请流程。

## 页面与导航

桌面使用独立顶栏和侧栏，主体独立滚动。窄屏用菜单按钮打开抽屉。返回用户端后恢复原导航。通知、消息和本人主页在新标签页打开，分别进入 `/notifications`、`/creator/messages` 和 `/me`。编辑个人资料从用户端「更多」进入，举报与投诉从「我的」进入。

| 路径 | 用途 |
| --- | --- |
| `/creator` | 本人内容、有效合作、待确认报价、已结算净收益、最近发布与合作提醒 |
| `/creator/posts` | A 方案内容清单，按发布状态、类型、时间和关键词筛选，包含已下架历史 |
| `/creator/publish` | 设计稿中的图文/文字推广发布页，含上传、移除图片和草稿预览 |
| `/creator/cooperations` | 合作房源清单、到期提醒与合作详情抽屉，右上入口进入寻找合作 |
| `/creator/discover` | 寻找合作，按房源展示可申请对象、筛选与分页，抽屉选择对象并提交报价 |
| `/creator/rewards` | A 方案净收益汇总、奖励状态筛选、详情与异议抽屉 |
| `/creator/wallet` | A 方案余额面板、本人分录流水、业务预留及流水详情 |
| `/creator/messages` | 私信及帖子卡片，使用 PERSONAL 会话 |
| `/creator/users/:id`、`/creator/posts/:id` | 工作台内的作者主页与公开帖子，受原有可见范围限制 |

全部工作台路由要求 `CREATOR`，前端进入时重新读取 `/api/me`；未登录转登录页，无身份转申请页。开通成功后仍进入 `/creator/cooperations`（显示名为合作房源），不改变角色授予规则。普通用户发帖与本人主页管理不受影响。

## 寻找合作与二级菜单 · 方案 A 落地

2026-11-26，按[寻找合作设计稿](designs/creator-discovery-a/README.md)落入正式前后端。左侧「推广合作」悬浮展开「合作房源」「寻找合作」，指针或键盘焦点进入子项时保持展开，离开后延迟 180ms 收起；访问任一合作子页时常驻展开并标识当前页。支持点击父项及方向键进入子项。

寻找合作采用三列 16:10 房源照片卡片，1280px 窗口显示两列。提供真实候选城市/区域、出租方式、月租范围、小区/房源名称、推荐/更新/租金排序及服务端分页（每页6处）。默认显示全部地区，不将设计示例城市当作用户所在地。当前标签页按账号保存筛选、页码和滚动位置；返回时重新读取房源资格。照片失败有占位且仍可申请。

### 候选与申请规则

- 候选来自原始房源当前公开审核版本，独立于推广帖子发现流。房源须 `APPROVED` 且已发布，出租对象仍在当前快照内，且没有 `ACTIVE` 租赁。
- 排除创作者本人的房源和同已核实产权人账号的房源。仅剔除当前创作者未到期的 `ACTIVE/PENDING` 合作对象，其他创作者的授权不影响本人申请资格。
- 曾经被房东接受的合作对象，只有勾选「包含曾合作房源」时才重新推荐，并显示曾合作标记。未被接受的拒绝/过期报价不标成曾合作。
- 先按对象资格和预算筛选，再按房源分组计数与分页。面积、可申请数量和最低月租来自本次匹配对象；不会让已经授权、已租或不符合预算的房间影响起租金。
- 推荐排序在明确筛选范围内优先从未合作过的对象，然后按更新时间和房源编号倒序；没有匹配分数、热度或收益预测。租金排序按符合条件的最低租金，再按更新时间及编号稳定排序。
- 点击申请时重新读取此房源当前可申请的全部对象，在抽屉中选择整套住房或具体房间。奖励由创作者报价，两项不能同时为零，金额上限与授权期限沿用原后端校验。
- 写入继续使用 `POST /api/cooperations`，服务加锁复核当前可用性、本人范围和重复合作。同内容网络失败重试复用 UUID，修改内容使用新 UUID。并发失效时显示错误并要求重新核对对象；成功后当前对象从列表移除，其他可申请房间保留。
- 成功可跳到 `/creator/cooperations?status=PENDING` 查看报价。房东确认之前没有该合作的推广发布入口。
- 旧 `/creator/cooperations?unitId=...` 转到寻找合作页，先按本人身份核对原出租对象。已有待确认或生效报价时，打开对应的「合作详情」。仅当前仍可推广的授权显示「发布推广帖」。撤销需二次确认，提交原合作版本。
- 原对象曾获授权且已经结束时，页面提示「包含曾合作房源并继续」。确认后重新核对。直接从链接进入申请时只可向原单元报价。若该单元消失或提交冲突后不再可用，保留说明并禁用提交。需要更换房间时从房源卡片重新选择，正常卡片申请依旧支持选择同套其他可申请房间。

### 新增只读接口

三个接口均要求认证身份具有 `CREATOR`。服务只读取本人候选范围，不接受指定其他创作者账号，不暴露门牌地址、产权资料、联系信息或他人报价。查询使用同一时间与可重复读快照，不修改合作过期状态，无数据库迁移。

| GET 接口 | 参数与响应 |
| --- | --- |
| `/api/creator/discovery/properties` | `city`（兼容杭州/杭州市）、`district`、`mode=空/WHOLE/ROOM`、`minRentFen`、`maxRentFen`、`keyword`、`includePast=false`、`sort=recommended/updated/rent`、`page=1`、`size=6`。返回 `{items,page,size,total}`；按房源计数，每项含公开名称/地区/小区/出租方式/照片/房东展示名/更新时间，以及可申请 `units` |
| `/api/creator/discovery/properties/{id}` | `includePast=false`。核对后返回该房源当前全部可申请对象；无资格或不存在时404。对象含 `unitId/name/area/monthlyRentFen/previouslyCooperated` |
| `/api/creator/discovery/regions` | `includePast=false`。按相同候选资格返回去重的 `city/district` 选项，不包含私有或无可申请对象的房源地区 |

`CreatorDiscoveryController/Service/Mapper` 独立承载推荐查询。先分页房源编号，再批量读取对象、公开字段和照片可见性，避免逐条查询。照片仅返回当前快照引用且为 `PUBLIC + PUBLIC_IMAGE + READY` 的文件，头像使用房东公开展示名首字。

### 本次截图与验证

- 正式页面运行截图：[寻找合作](designs/enjoy-rent-creator-discovery-a-implemented.png)、[合作房源](designs/enjoy-rent-creator-cooperation-properties-a-implemented.png)、[申请合作抽屉](designs/enjoy-rent-creator-discovery-apply-a-implemented.png)，均为1600×1040，使用浏览器拦截的示例数据。
- 依据 distinctive-ai-design 进行了两轮截图自查，修正通用标签样式造成的勾选框换行，恢复下拉框箭头，统一分页背景与实得金额层级。没有使用独立代理。
- 前端类型检查与生产构建通过；22项单元测试、32项桌面测试通过。覆盖悬浮/键盘菜单、筛选/排序/分页/返回位置、错误/空状态/图片失败、两间房选择、失败重试 UUID、并发失效核对、申请后的待确认状态及旧入口兼容。
- 55项相关后端用例最终通过：新增3项 Web 身份/参数测试、7项真实 MySQL 推荐池测试，以及3项管理接口测试、42项原工作流测试。数据库用例使用随机独立库并清理；测试中 JDBC 变更后显式清理同一测试事务的 MyBatis 缓存，以模拟下一请求的读取边界。
- 没有重启实际运行的 Java 服务或使用真实账号提交申请。需重启后端加载新接口，开发前端刷新；静态部署需更新 `frontend-user/dist`。

## 四个模块的 A 方案实现

2026-11-26，按确认的四页设计稿落入正式 Vue 路由，保留松石绿、80px 顶栏和224px侧栏；详情用原生模态抽屉承载，支持 Escape、焦点限制与关闭后焦点恢复。旧通用管理页面仍供房东和用户端使用。

- **内容管理**默认查看推广帖，可切换普通帖、全部类型，筛选发布状态及最近7/30/90天。图片使用后端既有解析规则，标明帖子图、房源图或展示文字。发布状态和合作授权分开显示；已下架内容在本人抽屉中阅读，不通过公开详情接口暴露。
- **推广合作**显示公开房源摘要、两类净奖励、状态和到期时间。申请报价前核对出租对象，支持从房源详情的 `unitId` 进入。费用按整数分逐笔四舍五入预览；失败保留输入，同内容重试复用请求 UUID。有效且可推广的合作可直接进入发布页，自动定位目标授权（包括后续分页）。撤销需在详情中确认，继续沿用版本校验接口。
- **推荐收益**累计已结算净额排除冲正，异议期预计净额和争议金额独立汇总，不受当前页或筛选影响。列表按状态、种类及房源/奖励/预约编号筛选；包含未通过记录。详情仅展示实际保存的截止、结算、冲正时间，不推算不存在的事件时间。异议仍调用原奖励接口。
- **我的资金**从实际本人余额和分录读取；可用/冻结变化按分录求和，操作后余额沿用账本历史查询。原结算与冲正分别保留。流水搜索在服务端分页前执行；业务预留独立分页。双角色账号的房东支出不提供其他创作者的收益详情入口。模拟充值保留在房东资金页面，没有新增真实提现。

### 管理只读接口

新增接口均要求 `CREATOR`，只认JWT身份（包括同时拥有管理员角色的账号），不接收目标用户ID；没有数据库迁移。列表默认 `page=1&size=8`，页码和每页数量沿用统一限制。

| GET 接口 | 筛选 / 响应 |
| --- | --- |
| `/api/creator/content` | `kind=all/normal/promotion`（默认promotion）；`status=all/PUBLIC/HIDDEN`；`keyword`；`days=0/7/30/90`。返回 `counts` 和 `posts` 分页，每项含 `post`、互动数、`imageSource`、公开房源摘要和授权状态 |
| `/api/creator/cooperations` | `status=all/PENDING/ACTIVE/ended/expiring`；`keyword` 搜索公开房源名称、房东账号或出租对象编号。返回状态计数、3天内到期数和合作分页；`publishable` 复用正式有效性判断 |
| `/api/creator/units/{unitId}` | 报价前核对公开、可出租、非本人或同产权人的房源；返回公开摘要，不含门牌地址、审核中快照和产权资料 |
| `/api/creator/units/{unitId}/entry` | 以认证创作者和原单元为准，返回房源与单元编号、本人未到期的待确认或生效合作及历史受理标记。当前单元下架后既有报价仍可查看，相关公开资料显示占位。过期未接受不计入历史 |
| `/api/creator/rewards` | `kind=all/ARRIVAL_REWARD/DEAL_REWARD`；`status=all/WAITING/SETTLED/DISPUTED/REVERSED/REJECTED`；`keyword`。返回全账户收益汇总、筛选范围状态计数及奖励分页 |
| `/api/creator/rewards/{id}` | 本人受益的奖励详情，其他账号（包括仅以管理员身份访问）返回404 |
| `/api/wallet/transactions` | 原接口新增可选 `keyword`，按流水号、业务键或备注搜索；其他参数和响应兼容原页面 |

内容列表中，普通帖的 `property` 为 `null`。推广帖的单元可用时，`property.available` 为 `true`，`unavailableReason` 为 `null`。单元不可用时，`available` 为 `false`。`RENTED` 表示当前公开单元已有生效租赁，列表标为「已出租」。`NOT_LISTED` 表示房源未上架或正在复核，`UNIT_MISSING` 表示单元或当前版本缺失。后两种原因和旧响应中缺失的原因均显示「暂不可用」。发布状态取自 `post.status`，合作状态取自 `authorizationStatus`。

列表过滤先于分页，标签计数采用相同类型/关键词条件；奖励顶部汇总固定为当前创作者全部记录。新增 `CreatorManagementController/Service/Mapper`，复用 `CommunityPostService.ownDetail`、合作视图与资金查询；只读查询不修改合作过期状态、不触发结算、不创建钱包。

### 实际截图与验证

页面截图由正式前端运行时生成，使用浏览器模拟接口与虚构资料，无样例写入业务数据库：

- [内容管理](designs/enjoy-rent-creator-content-a-implemented.png)、[推广合作](designs/enjoy-rent-creator-cooperations-a-implemented.png)、[推荐收益](designs/enjoy-rent-creator-rewards-a-implemented.png)、[我的资金](designs/enjoy-rent-creator-wallet-a-implemented.png)。
- [合作申请抽屉](designs/enjoy-rent-creator-cooperation-apply-a-implemented.png)、[收益详情抽屉](designs/enjoy-rent-creator-reward-detail-a-implemented.png)。
- JDK21编译及54项后端测试通过（管理/概览/钱包Web测试、真实MySQL工作流测试），验证本人隔离、隐藏历史、图片来源、到期计算、统计、异议、结算与冲正。测试仅使用随机隔离库并已清理。
- 前端类型检查、生产构建、22项单元测试和25项桌面浏览器测试通过；浏览器覆盖四页筛选/分页、报价失败重试、跨页授权定位、撤销、异议、双角色资金分录、抽屉和原用户端菜单流程。已自查1600×1040截图，并验证1280/1440电脑宽度无横向溢出。

上述截图来自管理页首次实现。2026-12-03 的可用性回归另行启动了真实 Spring 服务，连接当时独立测试主机上的随机隔离库，并用测试账号从桌面浏览器登录。混合列表返回 200，已出租及已移除单元的推广申请返回对应的 409，模拟租赁查询表不可访问时返回 503。1440 × 960 和 1280 × 900 下均核对了两种标签、五列连续内阴影与操作抽屉。[HTTP 与事务回归](../backend/src/test/java/com/enjoyrent/promotion/controller/CreatorContentAvailabilityLiveIT.java) · [真实页面截图脚本](../frontend-user/e2e/creator-content-availability-live.mjs)

按照[运行手册](runbook.md#验证和演示)准备 JDK 21 和本机隔离测试环境，在仓库根目录用 PowerShell 复查。截图生成在 `.local/creator-content-availability-1440.png` 和 `.local/creator-content-availability-1280.png`。

```powershell
npm.cmd --prefix frontend-user run build
mvn.cmd -f backend/pom.xml '-Dtest=CreatorContentAvailabilityLiveIT' '-Dcreator.content.browser=true' test
```

## 概览接口

```http
GET /api/creator/overview?kind=all&page=1&size=3
Authorization: Bearer <accessToken>
```

只读接口通过 JWT 确认本人，不接收目标用户编号。Spring Security 和业务服务均要求 `CREATOR`；仅有 `ADMIN` 或 `OWNER` 不能访问，同时具有管理员角色也只能查看本人。

| 参数 | 含义 |
| --- | --- |
| `kind` | `all`、`normal` 或 `promotion`，默认 `all` |
| `page` | 页码，从 1 开始，最大 10000 |
| `size` | 每页 1～50 条，接口默认 5；工作台最近发布请求 3 条 |

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "stats": {
      "publishedCount": 0,
      "normalCount": 0,
      "promotionCount": 0,
      "activeCooperations": 0,
      "expiringCooperations": 0,
      "pendingOffers": 0,
      "settledNetFen": 0
    },
    "posts": { "items": [], "page": 1, "size": 3, "total": 0 }
  }
}
```

| 响应字段 | 含义与口径 |
| --- | --- |
| `publishedCount` | 本人当前 `PUBLIC` 帖子数量，下架帖子不计入 |
| `normalCount`、`promotionCount` | 按是否关联合作拆分的公开帖子数量 |
| `activeCooperations` | 本人状态为 `ACTIVE` 且未到期的合作数量 |
| `expiringCooperations` | 上述有效合作中未来 3 天内到期的数量 |
| `pendingOffers` | 本人状态为 `PENDING` 且未到期的报价数量 |
| `settledNetFen` | 本人 `SETTLED` 奖励净额合计，排除已有冲正记录的奖励，单位为分 |
| `posts.items[].post` | 沿用帖子详情契约，包含图片兜底、正文、作者和版本信息 |
| `likeCount`、`favoriteCount`、`commentCount` | 每个列表项中帖子的点赞、收藏和未删除评论数量 |
| `posts.page`、`size`、`total` | 当前类型的分页信息，按帖子编号倒序 |

页面金额保留“模拟资金”标记。统计不是虚构样例；空数据、读取失败重试、类型筛选、分页与下架刷新均已接入。下架复用原接口与版本校验。

## 发布规则

仅提交本人 `ACTIVE` 且未过期的合作，后端再次验证归属、期限和房源可用状态。合作按每页 50 条读取，可继续加载；不会因为首批数据中没有有效合作就省略后续分页。

发布调用既有 `POST /api/creator/posts`。标题最多 100 字、正文最多 5000 字；图片最多 9 张，单张不超过 5 MiB，JPEG/PNG。图片可以留空，沿用当前规则：优先帖子原图，再取关联房源公开照片，两者均无图时显示文字。文字模式提交空图片列表，切回图文时保留本页尚未提交的图片草稿。地区由关联房源决定，不在此表单另填。

草稿预览显示当前标题、正文及本人上传首图；尚未加载的房源兜底图片以提示说明。上传中禁止提交，提交中禁用表单；失败保留当前页面草稿，成功进入内容管理。此处没有新增持久化草稿箱。

## 实现与验证

前端入口为 `CreatorWorkspace.vue`、`CreatorOverviewPage.vue` 和 `CreatorPublishPage.vue`，样式限定在 `.creator-app`。后端新增 `CreatorWorkspaceController`、`CreatorWorkspaceService`、`CreatorWorkspaceMapper` 与概览 DTO/model，遵循现有推广模块分层。概览只读既有表，未改动数据库结构或数据，没有迁移步骤。

- JDK21：`CreatorWorkspaceWebTest` 与 `WorkflowPersistenceIT` 共 42 项通过，覆盖权限、账号隔离、计数、筛选及结算/冲正；使用随机隔离 MySQL 库，已清理。
- 前端类型检查、生产构建与 22 项单元测试通过。
- 工作台与用户菜单共 16 项桌面浏览器测试通过，使用模拟 HTTP/WebSocket，覆盖新标签页、固定区域、发布、失败重试和原角色申请路径。
- 已自查[工作台首页实际截图](designs/enjoy-rent-creator-overview-implemented.png)与[推广发布实际截图](designs/enjoy-rent-creator-publish-implemented.png)。截图使用虚构测试资料，未向业务库写入样例。

未启动或重启实际 Java 后端，未执行真实接口联调。使用新概览接口前需由用户重启后端；开发中的前端刷新后即可加载新页面。
