# 享租客首页设计图

## 推广合作子菜单与寻找合作 · 方案 A

此方案已落入正式前后端。实际运行截图见[寻找合作](enjoy-rent-creator-discovery-a-implemented.png)、[合作房源](enjoy-rent-creator-cooperation-properties-a-implemented.png)、[申请合作抽屉](enjoy-rent-creator-discovery-apply-a-implemented.png)；接口与验证记录见[创作者工作台](../creator-workspace.md)。以下保留独立设计原型供比较。

2026-11-26，按确认的方案 A 新增[寻找合作](enjoy-rent-creator-discovery-a.png)、[合作房源](enjoy-rent-creator-cooperation-properties-a.png)、[申请合作抽屉](enjoy-rent-creator-discovery-apply-a.png)三张 1600 × 1040 桌面设计图。松石绿主题，推广合作下展开两个子菜单，三列房源照片卡片与按出租对象申请的抽屉。可打开[独立交互原型](creator-discovery-a/index.html)，设计说明及验证边界见[交付记录](creator-discovery-a/README.md)。本轮仅设计产物，未修改正式业务代码，所有数据均为示例。

## 创作者四个模块 · 方案 A 设计稿

此方案已落入正式页面，实际截图见[内容管理](enjoy-rent-creator-content-a-implemented.png)、[推广合作](enjoy-rent-creator-cooperations-a-implemented.png)、[推荐收益](enjoy-rent-creator-rewards-a-implemented.png)、[我的资金](enjoy-rent-creator-wallet-a-implemented.png)，以及[合作申请](enjoy-rent-creator-cooperation-apply-a-implemented.png)、[收益详情](enjoy-rent-creator-reward-detail-a-implemented.png)抽屉。接口与验证边界见[创作者工作台](../creator-workspace.md)。下方独立原型保留作设计参考。

2026-11-26，按确认的方案 A 新增[内容管理](enjoy-rent-creator-content-a.png)、[推广合作](enjoy-rent-creator-cooperations-a.png)、[推荐收益](enjoy-rent-creator-rewards-a.png)、[我的资金](enjoy-rent-creator-wallet-a.png)四张电脑端设计图，以及[合作申请抽屉](enjoy-rent-creator-cooperation-apply-a.png)、[收益详情抽屉](enjoy-rent-creator-reward-detail-a.png)。均为 1600 × 1040、松石绿主题。

打开[四页交互预览](creator-modules-a/index.html)，说明及验证边界见[方案 A 交付记录](creator-modules-a/README.md)。本轮仅新增设计产物，未改业务代码；全部记录为示例，未调用真实业务接口。

## 创作者工作台独立页面设计与实现 · 2026-11-26

已按此稿实现独立工作台，原设计稿保留供参考。实际界面见[工作台首页](enjoy-rent-creator-overview-implemented.png)和[发布推广帖](enjoy-rent-creator-publish-implemented.png)，入口、只读概览接口及验证记录见[创作者工作台](../creator-workspace.md)。已有创作者从“更多”进入时，在新标签页打开工作台，原用户端保留。

根据现有创作者业务和用户提供的创作平台参考图，采用独立顶栏、224px 固定业务侧栏与松石绿主色 `#147d73`。从“更多 → 创作者工作台”进入后使用专属导航，右上角提供返回享租客、通知、消息和账号入口。

- [工作台首页设计图](enjoy-rent-creator-overview-desktop.png)：1600 × 1040，内容与合作摘要、最近发布、合作提醒。
- [发布页面设计图](enjoy-rent-creator-publish-desktop.png)：1600 × 1040，图文/文字切换、图片区域、正文和推广设置。
- [可交互 HTML 设计稿](enjoy-rent-creator-workspace.html)：本地打开，通过侧栏“发布推广帖”和“工作台首页”切换；支持内容筛选、图文/文字切换和本地图片预览。其余业务入口仅解释预期去向。按用户标注删除侧栏的两处分组标题和发布设置中的帖子类型选择。

| 位置 | 建议菜单 | 职责 |
| --- | --- | --- |
| 侧栏顶部主按钮 | 发布推广帖 | 仅发布推广帖，必须关联本人已授权房源，图片选填 |
| 一级导航 | 工作台首页 | 聚合内容、合作、报价和奖励摘要；新增页面 |
| 一级导航 | 内容管理 | 普通帖、推广帖、已下架内容 |
| 一级导航 | 推广合作 | 合作申请、报价、授权与到期状态 |
| 一级导航 | 推荐收益 | 到场奖励、独立成交奖励、结算状态 |
| 一级导航 | 我的资金 | 可用余额、预留资金、账户流水 |
| 侧栏底部 | 帮助与规则、个人设置 | 复用已有帮助/设置入口，集中呈现推广规则 |

独立布局、概览和发布页面已接入现有应用：`/creator` 使用只读概览接口，`/creator/posts` 管理内容，`/creator/publish` 强制选择本人有效合作并通过 `POST /api/creator/posts` 发布。普通入口 `/posts/new` 保留。合作、收益和资金沿用现有路径，本次不需要数据库迁移。

首版不单独扩展视频发布、草稿箱、数据看板、活动中心、素材库或创作学院。后续有需求时，草稿归入内容管理；有明确统计口径后再增加独立数据页。首页汇总、到期提醒、发布前本页草稿预览已实现；原 HTML 仍为交互原型，不调用业务接口。

设计图里的用户名、帖子、合作、互动与金额均为示例，不是当前账号数据。图片复用项目本地设计素材。资金保留“模拟资金”标识，不设计真实提现入口。推广发布必须关联本人有效合作，使用房源地区，允许不上传图片。展示图片优先取帖子原图，其次取关联房源当前公开版本的图片，仍无图则为文字帖；不会把房东照片写入帖子原始图片列表。上传限制沿用 9 张、每张不超过 5 MiB、JPEG/PNG，标题 100 字、正文 5000 字。

设计稿截图由本地 HTML 在无界面 Edge 中实际渲染；截图脚本检查删除项、房源必选、图文/文字切换、字数显示及 1280px 桌面宽度无横向溢出。设计稿重导出命令：`node docs/designs/render-creator-workspace.mjs`，依赖用户端现有 Playwright 和本机 Edge。`implemented.png` 则来自正式前端的桌面浏览器测试并已自查。业务规则验证见[帖子与找房规则](../discovery-posts.md)及[工作台实现](../creator-workspace.md)，未启动真实后端联调。

---

2026-11-24 用户菜单重组：`enjoy-rent-home-desktop.png` 现为帖子首页；原房源浏览改为 [找房](enjoy-rent-find-desktop.png)。新增 [我的浮层](enjoy-rent-user-menu-desktop.png) 与 [更多浮层](enjoy-rent-user-more-desktop.png)，说明见 [用户端工程边界](../frontend-user.md)。
交付日期：2026-11-23。根据用户提供的首页参考图，在现有 Vue 项目中实现并截图导出。

2026-11-24 新增通知页实际截图：[评论](enjoy-rent-notifications-comments-desktop.png)、[赞和收藏](enjoy-rent-notifications-reactions-desktop.png)、[新增关注](enjoy-rent-notifications-follows-desktop.png)。均为 1440 × 1040 电脑端，采用全局固定侧栏、搜索框、固定分类与独立滚动列表。关注图展示回关、互相关注、关注和已关注，数据为测试夹具、头像为昵称首字。说明见 [通知界面与用户关注](../social-notifications.md)。

已按用户确认，将这版松石绿设计作为默认路由 `/` 的正式首页。实际房源由现有 API 加载，布局与下列设计图一致。

这里保留当时的电脑端设计稿。2026 年 12 月的版本同时覆盖桌面和窄屏，当前页面和浏览器检查见[用户端验收](../用户端页面验收.md)和[管理端验收](../管理端页面验收.md)。

2026-11-24 新增 [电脑端消息页](enjoy-rent-messages-desktop.png)，1440 × 960。固定全局侧栏、独立会话列表、固定联系人标题与底部文字输入框，右侧以纸飞机图标加「发送」替代表情入口。截图使用虚构联系人与消息，昵称首字作为头像，不含演示数据写库。功能与接口说明见 [消息界面与 WebSocket](../conversations-websocket.md)。

2026-11-24首页精简：横向导航仅保留居中的“推荐”，筛选按钮、出租方式面板及其他分类入口已移除；顶部城市与关键词搜索继续使用。三张电脑端设计图已重新导出。

| 文件 | 说明 |
| --- | --- |
| [电脑端首屏](enjoy-rent-home-desktop.png) | 1440 × 900；固定左侧导航、固定顶部搜索与四列照片瀑布流 |
| [主体滚动后的完整界面](enjoy-rent-home-full.png) | 1440 × 900；推荐区滚动 600px 后，左侧菜单、登录入口与顶部搜索的位置均保持不变 |
| [电脑端帖子浮窗](enjoy-rent-post-desktop.png) | 1440 × 1000；图片、房东信息、正文评论和固定互动栏四分区 |

设计以白底和浅灰导航承载照片，主色调整为松石绿 `#147d73`，用于品牌、分类下划线、租金与按钮；筛选标签和键盘焦点采用配套的浅绿色。房源卡片保留标题、位置、面积、出租方式和月租，主导航提供社区、发布、预约、通知、消息与个人资料入口。

页面分为固定左侧菜单、固定顶部搜索、右下方可独立滚动的推荐主体三部分。首页限定为视口高度，鼠标滚轮和键盘翻页作用于推荐主体；“回到顶部”与重新搜索也只重置主体滚动位置。`full.png` 已替换为滚动后的实际视口截图，用于与首屏对照固定区域，不再使用展开整个文档的长图。

这些图片来自实际页面，不是生成式概念图。截图使用测试注入的虚构示例房源与已有本地照片，正式页面继续从真实 API 读取数据；示例数据未写入业务数据库。

设计代码位于 `frontend-user/src/views/BrowsePage.vue`、`frontend-user/src/components/DiscoverySidebar.vue` 与 `frontend-user/src/discovery.css`。`frontend-user/e2e/browse.spec.ts` 验证首页行为并导出上述设计图。

本次固定布局修正：类型检查、生产构建、15 项首页及基本业务浏览器测试通过，包含滚轮滚动、固定区域位置比较、键盘翻页与返回主体顶部。首次改版曾完成 22 项单元测试、47 项完整浏览器测试。设计截图已重新导出并自查，未做真实后端联调。

主色调整历史验证：类型检查、生产构建与 9 项首页浏览器测试通过，电脑端首屏和主体滚动后的界面已重新导出，保留三分区固定布局。

帖子浮窗已接入真实房东展示资料、点赞、收藏与公开评论接口，交互说明和数据安装记录见 [房源帖子浮窗与互动](../property-posts.md)。浮窗初版通过后端14项、前端22项单元测试和54项浏览器测试；随后按用户要求删除2项手机用例。截图中的房源、昵称、评论及互动计数为测试夹具，正式页面读取真实数据。

电脑端清理验证：类型检查、生产构建和52项电脑端浏览器测试通过。已删除手机专用样式、模板节点、两项测试与两张设计图，电脑端截图已刷新。本轮未修改后端代码或数据库。

2026-11-24推荐栏精简验证：类型检查、生产构建和19项首页及基础流程浏览器测试通过，包含推荐居中、筛选器移除、城市关键词搜索、分页和帖子浮窗回归。设计图已刷新；本次未接入地理位置获取，未修改后端或数据库。

