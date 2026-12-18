# 首页帖子搜索实施与验收

2026-12-08。用户端只有首页 `/` 提供关键词搜索，管理端没有关键词搜索框。搜索沿用 `GET /api/posts`，使用 `q`、`page`、`size`，默认每页 12 条。共享开发库 `enjoy_rent` 已执行首页搜索增量迁移。

全文索引现已支持优化后的查询。长词匹配、单字搜索、排序和精确总数沿用原规则，改动无需新增索引或执行 DDL。三种模式的开关、实测耗时和复验方法见[首页搜索性能对照](home-search-benchmark/README.md)。

## 开发库“衣柜”搜索 503 修复

修复前，5173 前端代理与 8088 后端对同一条“衣柜”查询均返回 503，单字“衣”和空词均返回 200。开发库当时缺少 `community_post(title, body)` 全文索引，直接执行 `MATCH` 得到 MySQL 1191。

经用户授权，「数据库开发对话」在 MySQL 8.4.13 的共享开发库执行了[存量迁移](../infra/sql/migrate_home_post_search.sql)。`ft_home_post_text` 使用 ngram 解析器和双字配置，列表与计数的执行计划均使用该索引。迁移前后都是 22 篇帖子，原有帖子的标题和正文保持一致。

复验 `GET /api/posts?q=衣柜&page=1&size=12`，5173 和 8088 均返回 HTTP 200、业务码 0、总数 5，帖子顺序与独立查询核对一致。每页改为 2 条时，前三页分别返回 2、2、1 条，第 4 页为空，各页总数均为 5。

## 搜索和展示规则

- 空词走原推荐逻辑。推荐榜暂不可用时按发布时间、帖子 ID 倒序。未启用推荐服务的部署保留原先的 ID 倒序。
- 有词时直接查询全部合格帖子。原输入上限 100，服务端先做 Unicode NFKC 规范化和大小写归一，再按标点及空白拆开。小词表从左到右优先匹配最长词，保留未知的连续文字，并按首次出现的顺序去重。纯符号返回 HTTP 400 和“请输入关键词”。
- 两字及以上的词由后端生成带引号的布尔查询。例如，“地铁通勤”和“地铁 通勤”都生成 `"地铁" "通勤"`。MyBatis 绑定全部参数。引号、加减号和星号等用户输入均按分隔符处理。
- 联合全文索引召回至少命中一个长词的帖子。随后在候选内核对长词是否连续出现在标题或正文，避免把分散的相邻字对误算成整词。长短词混合时，单字只给已入选的帖子计分。仅有单字时用 `LOCATE` 查找其中任意一个。
- 数据库按四项依次降序排列后分页，即整篇命中的不同词数、标题命中的不同词数、发布时间、帖子 ID。同一词在标题和正文多次出现，整篇仍只计一分。第一版不含热度加权、独立搜索引擎、搜索结果缓存和消息同步。
- 推荐、搜索和首页回退共用原推荐的展示资格。普通帖须公开。推广帖还须合作有效且未过期、作者启用且与合作创作者一致、排除房东本人及同认证业主、房源已审核上架、当前版本内确有该出租单元，并且单元没有生效中的成交意向。
- 每次首页请求共用一个数据库判定时刻和可重复读事务。列表和计数在分页前使用相同条件，再批量读取当页卡片、当前用户的帖子及房源已读标记，按原 ID 顺序返回。租金只读公开房源版本中的单元月租。
- 首页显示已提交的关键词和总数。修改输入框后，翻页和失败重试仍使用已提交词和目标页。清除或点击“推荐”返回推荐第一页。平台暂无公开帖与搜索零结果使用不同提示。“去找房”进入 `/find`。

## 移除的入口

| 原入口 | 现在如何完成操作 |
| --- | --- |
| 公共页顶的 `DiscoverySearch`，包括通知、收藏、个人主页、普通帖子详情、服务等使用公共布局的页面 | 删除组件和挂载，保留侧栏导航。发布或编辑帖子、房源单元详情、我的订单、创作者申请的独立页顶也移除了该组件。 |
| 找房 `/find` 的 `FindToolbar` 关键词框和搜索按钮 | 保留省市区、预算、出租方式、定位、应用和重置。旧链接的 `q`、`keyword` 不进入查询。 |
| 创作者的寻找合作、合作房源、内容管理、推荐收益、资金流水 | 分别按原有地区、预算、出租方式、合作状态、帖子类型及时间、奖励类型及状态、资金记录分类等浏览。恢复旧会话只读取已知结构化字段。 |
| 创作者申请的“选择我的普通帖”弹窗 | 按当前账号原有权限分页，单选、预览并使用样稿。 |
| 租客预约的房源或小区搜索 | 从公开房源分页选择出租单元，按原接口核对单元可预约状态。既有单元直达入口保留。 |
| 房东意向列表的“查找房源或意向号”，以及房源和租客两个选择弹窗 | 在当前房东各自的候选快照中翻页、暂选，再应用房源和租客筛选，可取交集。 |
| 帖子转发的“搜索最近聊天” | 从当前工作区已有的最近会话中选择，支持加载下一页、多选和附言。 |
| 管理端 | 原有业务页面没有独立关键词搜索。清理废弃样式，保留对账账号等精确业务值、材料填写和审核操作。 |

原有业务 API 的可选筛选参数继续兼容其他调用方。本次移除的是页面控件、关键词状态和页面发出的关键词参数。首页全文查询只在 `GET /api/posts` 使用。

## 迁移与回退

1. 用与部署相同版本的 MySQL 核对目标库、版本、双字配置和现有索引。新库建表前也核对 `@@ngram_token_size = 2`。该变量在 MySQL 启动时设置，详见 [MySQL 8.4 ngram 说明](https://dev.mysql.com/doc/refman/8.4/en/fulltext-search-ngram.html)。

   ```sql
   SELECT DATABASE(), VERSION(), @@GLOBAL.ngram_token_size;
   -- 仅在已有帖子表时执行
   SHOW CREATE TABLE community_post;
   ```

2. 新库可用整库初始化脚本 [enjoy_rent_schema.sql](../infra/sql/enjoy_rent_schema.sql)，或沿用项目的分模块安装顺序，其中 [create_promotion_tables.sql](../infra/sql/create_promotion_tables.sql) 创建帖子表及索引。两条安装路线选一条即可。已有表使用单独的 [增量脚本](../infra/sql/migrate_home_post_search.sql)，一次执行，不用整库初始化替代升级。
3. 存量库先保持旧文本模式，核对备份、可用磁盘、长事务，安排暂停帖子写入。用选定目标库的独立客户端连接批量执行脚本，遇错退出。下面是 Windows 命令提示符示例，登录配置和库名应替换为实际值。

   ```cmd
   mysql --login-path=release --default-character-set=utf8mb4 --database=TARGET_DB < infra/sql/migrate_home_post_search.sql
   ```

   增量脚本校验 8.4.x 和双字配置，使用 `ALGORITHM=INPLACE, LOCK=SHARED`。15 秒是获取元数据锁的等待上限，不代表建索引可在 15 秒内完成。各建表脚本只在创建该全文索引的会话暂时关闭停用词，随后恢复，保留“A座”“WiFi”等表达。相关设置见 [MySQL InnoDB 全文停用词配置](https://dev.mysql.com/doc/refman/8.4/en/innodb-parameters.html#sysvar_innodb_ft_enable_stopword)。
4. 用 `SHOW CREATE TABLE` 核实 `ft_home_post_text (title,body) WITH PARSER ngram`。在目标库副本确认下方两种查询的执行计划和延迟，再启用 `HOME_SEARCH_FULLTEXT_ENABLED=true` 并重启应用实例。新代码默认开启全文搜索，先发代码再迁移时须显式设为 `false`。
5. 回退时设置 `HOME_SEARCH_FULLTEXT_ENABLED=false` 并重启实例。旧路径在标题、正文上对清理后的整串文字做 `LOCATE`，按 ID 倒序，仍沿用同一展示资格、分页总数和已读状态。切换无需删除索引，索引保留期间写入仍有维护成本。

## 全文索引初版验收数据

### 隔离库与排名

- 实测环境为 MySQL 8.4.13，`@@ngram_token_size=2`。共 12,008 篇合成帖子，包含 12,000 篇批量样本和 8 篇定向样本。共有 11,383 篇公开帖，去除过期推广后，首页可展示 11,382 篇。
- 两条新库建表路径均验证了联合索引的列顺序、ngram 解析器，以及建索引之后新写入的“A座”和“WiFi”可被查到。另一个随机库从未有全文索引的旧表开始，先用回退模式访问真实 HTTP 接口，再执行增量迁移。数据库、SQL、HTTP 和卡片组装使用真实实现。登录会话及限流使用测试替身，推荐榜使用固定候选 ID，以便验证榜外旧帖可以被找到。
- “地铁通勤”按每页两条返回 `[1, 2]`、`[4, 3]`，两页的总数均为 4。第 1 篇《地铁通勤日记》在标题命中两词，第 2 篇《地铁周记》在标题、正文各命中一词，第 3 篇《地铁游记》反复提到同一词，仍只计一分。第 4 篇与第 3 篇同一发布时间，按 ID 排在第 3 篇前。
- 验证了隐藏帖、过期或撤销合作、作者停用或与合作不符、同认证业主、房源下架、当前版本缺少出租单元、单元有生效意向等情况。作为测试用户可以看到自己的两种已读标记，匿名用户没有这些标记。返回的月租 180,000 分来自单元快照。
- “WiFi 猫”只返回包含连续“WiFi”的旧帖。另一篇只有“wi if fi”和“猫”的帖子未进入列表或总数。纯符号、超过 100 字均返回 400。空关键词分别验证了指定推荐顺序、推荐不可用时按发布时间回退，以及关闭推荐服务时按 ID 倒序。

### 执行计划与首次建索引

| 查询 | `community_post` 的 EXPLAIN 访问方式 | 索引 | 估算行数 |
| --- | --- | --- | ---: |
| 全文“地铁通勤”的列表 | `fulltext` | `ft_home_post_text` | 1 |
| 全文“地铁通勤”的计数 | `fulltext` | `ft_home_post_text` | 1 |
| 单字“猫”的列表 | `ALL` | 无 | 11,716 |
| 旧模式“地铁通勤”的列表 | `range` | `idx_post_public` | 5,858 |

以上是对实际 MyBatis 绑定 SQL 执行的 EXPLAIN，行数是优化器估算。最终这轮增量迁移耗时 **10.36 秒**。测试观察到 `SHARED_NO_WRITE` 锁后，用另一条连接更新一篇帖子，写入耗时 **10.11 秒**。此前约 1.2 万行的隔离演练也记录过 **11.43 秒**的写入等待。生产窗口需要在接近生产数据量、磁盘和并发负载的副本上另行确定。

### P95 实测

在同一个已迁移的测试库中，用两种配置逐词请求第一页，每页 12 条。每种配置对 27 个有效输入预热 1 轮、记录 4 轮，每列各 108 个样本。单线程依次调用 ID 列表 Mapper、计数 Mapper 和匿名 HTTP 接口，按最近秩法取 P95。Mapper 时间包含 JDBC 和测试连接开销，HTTP 时间包含独立请求的资格查询、卡片组装、计数和序列化。

| 模式 | 列表 P95 | 计数 P95 | HTTP 接口 P95 |
| --- | ---: | ---: | ---: |
| 全文 | 399.11 ms | 387.46 ms | 804.22 ms |
| 旧文本回退 | 478.94 ms | 412.95 ms | 902.60 ms |

### 28 组前五条对照

数字是帖子 ID。少于五条时列出全部结果。“总数”是相同条件下所有可展示帖子的数量。

| 输入 | 全文前五条 | 总数 | 旧文本前五条 | 总数 |
| --- | --- | ---: | --- | ---: |
| `地铁通勤` | 1, 2, 4, 3 | 4 | 1 | 1 |
| `地铁 通勤` | 1, 2, 4, 3 | 4 | — | 0 |
| `地铁地铁 通勤` | 1, 2, 4, 3 | 4 | — | 0 |
| `地铁` | 4, 3, 2, 1 | 4 | 4, 3, 2, 1 | 4 |
| `通勤` | 1, 2 | 2 | 2, 1 | 2 |
| `地铁 猫` | 4, 3, 2, 1 | 4 | — | 0 |
| `猫` | 8, 4, 12997, 12992, 12987 | 2282 | 12997, 12992, 12987, 12982, 12977 | 2282 |
| `猫 狗` | 8, 4, 12997, 12996, 12992 | 4562 | — | 0 |
| `河景` | 4 | 1 | 4 | 1 |
| `合租室友` | 13000, 12992, 12984, 12976, 12968 | 1428 | 13000, 12992, 12984, 12976, 12968 | 1428 |
| `阳台 采光` | 12993, 12985, 12977, 12961, 12953 | 1416 | — | 0 |
| `整租` | 12994, 12986, 12978, 12970, 12962 | 1428 | 12994, 12986, 12978, 12970, 12962 | 1428 |
| `短租` | 12995, 12987, 12979, 12971, 12963 | 1416 | 12995, 12987, 12979, 12971, 12963 | 1416 |
| `主卧` | 12995, 12987, 12979, 12971, 12963 | 1416 | 12995, 12987, 12979, 12971, 12963 | 1416 |
| `电梯` | 12996, 12980, 12972, 12964, 12956 | 1416 | 12996, 12980, 12972, 12964, 12956 | 1416 |
| `公寓` | 12994, 12986, 12978, 12970, 12962 | 1428 | 12994, 12986, 12978, 12970, 12962 | 1428 |
| `隔音` | 12997, 12989, 12981, 12973, 12965 | 1428 | 12997, 12989, 12981, 12973, 12965 | 1428 |
| `厨房` | 12996, 12980, 12972, 12964, 12956 | 1416 | 12996, 12980, 12972, 12964, 12956 | 1416 |
| `押一付三` | 13000, 12995, 12990, 12985, 12980 | 2280 | 13000, 12995, 12990, 12985, 12980 | 2280 |
| `转租` | 12997, 12989, 12981, 12973, 12965 | 1428 | 12997, 12989, 12981, 12973, 12965 | 1428 |
| `西溪绿道` | 12998, 12990, 12982, 12974, 12966 | 1416 | 12998, 12990, 12982, 12974, 12966 | 1416 |
| `1234` | 12998, 12993, 12983, 12978, 12973 | 2268 | 12998, 12993, 12983, 12978, 12973 | 2268 |
| `Loft` | 12999, 12994, 12989, 12984, 12979 | 2268 | 12999, 12994, 12989, 12984, 12979 | 2268 |
| `A座` | 7 | 1 | 7 | 1 |
| `WiFi` | 7 | 1 | 7 | 1 |
| `绝无匹配` | — | 0 | — | 0 |
| `-地铁* +通勤` | 1, 2, 4, 3 | 4 | — | 0 |
| `!!!` | HTTP 400 | — | HTTP 400 | — |

### 两端构建与界面验证

- 两端均通过 Vue 类型检查与生产构建。用户端 Vitest 共 28 项通过，源码检查遍历了用户端 96 个、管理端 12 个 Vue 页面及组件，唯一关键词输入和搜索表单都在 `FeedPage.vue`。
- 无头 Edge 对用户端的首页、找房、创作者业务、选择和转发等执行了 21 项定向回归，另有个人主页 6 项。管理端 6 项全部通过。覆盖 1440px 和 390px，管理端的六个实际页面在两种宽度下逐一检查。上述浏览器回归使用模拟接口，个人主页附加用例在桌面运行。
- 已核验结果标题、总数、长词换行、纯符号错误反馈、翻页失败后重试、清除和返回推荐、结果卡的视觉顺序。筛选覆盖了找房的地区、预算和出租方式，选择覆盖了授权分页、房东快照令牌以及最近聊天会话。见[桌面截图](home-post-search-desktop.png)和[窄屏截图](home-post-search-mobile.png)。
- 后端运行所有默认 `*Test`、`HomePostSearchHttpIT` 和 `WorkflowPersistenceIT`，共 207 项，206 项通过，0 失败、0 错误。Windows 未允许测试进程创建符号链接，原有的 `LocalFileStorageTest.rejectsSymbolicLinkTargets` 因此跳过。47 项持久化工作流回归包含在此总数内。本轮测试创建的 4 个随机库均已清理。

### 上线前仍需验证

生产库尚未执行 DDL。生产等量数据的建索引窗口、高并发下的 P95 和真实搜索词的召回质量仍需验证。尤其要观察纯单字、大范围命中时的列表与计数耗时。本次浏览器测试未连接正式业务账号，未跑向业务库写入的手工脚本。

## 改动文件索引

下表按本次任务列出文件。工作区已有的聊天、资料及工作台等其他业务改动不计入本次交付。

| 范围 | 主要文件或目录内文件 |
| --- | --- |
| 首页服务和 SQL 映射 | `backend/src/main/java/com/enjoyrent/promotion/service/DiscoveryService.java`、`mapper/HomePostSearchMapper.java`、`ranking/HomeSearchTerms.java`、`ranking/HomePostEligibility.java`、`ranking/HomeRankQuery.java`、`ranking/HomeFeed.java`，以及 `backend/src/main/resources/application.yml` |
| 数据库 | 上文两份新库脚本和存量迁移脚本。`.gitignore` 将新增交付文件及隔离测试使用的原有 `infra/sql/migrate_phase3_posts.sql` 纳入版本管理范围。后者是原推荐功能的依赖，已安装三期的库不应为搜索重复执行。 |
| 首页与公共布局 | `frontend-user/src/App.vue`、`views/FeedPage.vue`、`views/BrowsePage.vue`、`components/FindToolbar.vue`，删除 `components/DiscoverySearch.vue`。页顶调用方为 `views/CreatorEnrollmentPage.vue`、`views/OrdersPage.vue`、`views/PostEditor.vue`、`views/PropertyPage.vue`。 |
| 创作者业务 | `frontend-user/src/views/` 下的 `CreatorDiscoveryPage.vue`、`CreatorCooperationsPage.vue`、`CreatorPosts.vue`、`CreatorRewardsPage.vue`、`CreatorWalletPage.vue`，以及 `src/creator-discovery.ts`、`src/creator-management.ts`。 |
| 选择和转发 | `frontend-user/src/components/` 下的 `CreatorSamplePicker.vue`、`PostShare.vue`、`orders/BookingUnitPicker.vue`、`owner-bookings/OwnerIntentPicker.vue`、`owner-bookings/OwnerIntentRegister.vue`、`owner-bookings/OwnerBookingFollowup.vue`。 |
| 布局和样式 | 用户端的 `discovery.css`、`find.css`、`user-shell.css`、`notifications.css`、`orders.css`、`post-compose.css`、`post-share.css`、`unit-detail.css`、`creator-application.css`、`creator-discovery.css`、`creator-management.css`、`components/orders/orders-booking.css`、`components/owner-bookings/owner-intent-filters.css`，两端的 `src/style.css`，以及 `business-notices.css`、`user-home.css` 中的布局说明。 |
| 后端测试 | `backend/src/test/java/com/enjoyrent/` 下的 `promotion/ranking/HomeSearchTermsTest.java`、`promotion/ranking/HomeSearchRankFixture.java`、`infrastructure/cache/HomePostSearchHttpIT.java`、`wallet/WorkflowPersistenceIT.java`。 |
| 前端测试 | 两端 Vue 源码盘点 `frontend-user/src/home-search-surfaces.test.ts`，用户端的 `e2e/home-search.spec.ts`、`creator-discovery.spec.ts`、`creator-management.spec.ts`、`discovery.spec.ts`、`post-share.spec.ts`、`notifications.spec.ts`、`user-shell.spec.ts`、`user-home.spec.ts` 与管理端的 `e2e/admin.spec.ts`。用户端手动脚本 `creator-enrollment-live.mjs`、`orders-live.mjs`、`owner-intent-filters-live.mjs` 也移除了对旧控件的依赖。 |
| 接口与说明 | `docs/apifox/enjoy-rent.openapi.json`、`docs/discovery-posts.md`、`docs/booking.md`、`docs/creator-role.md`、`docs/frontend.md`、`docs/frontend-design.md`、`docs/social-notifications.md` 和本文。 |
| 截图 | `docs/home-post-search-desktop.png`、`docs/home-post-search-mobile.png`。现有首页回归也重新生成了 `docs/designs/enjoy-rent-home-desktop.png`。 |

## 复验

按[运行手册](runbook.md#验证和演示)准备 JDK 21 和 MySQL 8.4 隔离测试环境。`HomePostSearchHttpIT` 默认连接本机 13306，以专用测试账号创建并清理随机库。测试夹具只接受 `127.0.0.1` 或 `localhost`。如更改本机端口，可使用 `-Dtest.mysql.port` 指定。当前基准输出 `HOME_ENV`、`HOME_DDL`、`HOME_PLAN` 和 `HOME_COMPARE`，另保存逐请求样本及实际执行计划。上文的初版数字来自旧基准。

```powershell
mvn.cmd -f backend/pom.xml '-Dtest=HomeSearchTermsTest,HomePostSearchHttpIT' test
```

用户端在 `frontend-user` 下运行 `npm run build`、`npm test`，再运行 `npm run test:e2e -- home-search.spec.ts`。管理端在 `frontend-admin` 下运行 `npm run build` 和 `npm run test:e2e -- admin.spec.ts`。两个 Playwright 项目使用本地构建和模拟业务接口，数据库集成测试另行使用真实 HTTP 和 MySQL。
