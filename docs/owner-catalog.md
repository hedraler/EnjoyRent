# 房东认证、房源与出租对象

模块日期：2026-11-14。基础地址沿用`http://127.0.0.1:8088`，认证协议见[JWT说明](auth-jwt.md)，图片协议见[文件说明](files.md)。

## 房东认证

首次申请人同时提交身份与首套住房资料。房屋须由申请人单独所有，并由本人直租。已有认证身份的房东可在「我的房源 → 新增住房认证」直接提交另一套住房的产权材料。官方样图单独标注「示例」，支持打开原尺寸图片。[样图来源](https://zfzl.fgj.sh.gov.cn/ht_txt_show/img/down/box95.png)

| 方法 | 路径 | 权限与结果 |
| --- | --- | --- |
| POST | `/api/owner-applications` | 登录申请人一次提交身份和首套产权，成功返回 201 |
| GET | `/api/owner-applications` | 本人的身份记录、材料、审核历史及同组 `firstHousing` |
| POST | `/api/owner/housing-applications` | OWNER 提交新增住房，成功返回 201 |
| GET | `/api/owner/housing-applications` | OWNER 查询本人产权，`available=true` 筛选可用于创建出租房源的记录 |
| GET | `/api/admin/owner-applications` | ADMIN 身份队列 |
| POST | `/api/admin/owner-applications/{id}/review` | ADMIN 核对证件、姓名和已核实的身份证号码，记录身份审核决定 |
| GET | `/api/admin/housing-applications` | ADMIN 产权队列，含申请人姓名和完整证载信息 |
| POST | `/api/admin/housing-applications/{id}/review` | ADMIN 核对证号、权利人、单独所有及坐落，记录产权审核决定 |

列表使用 `page` 和 `size` 分页，默认第 1 页、每页 10 条，最多 50 条。两个审核队列均支持 `PENDING`、`APPROVED` 和 `REJECTED`，默认读取待审记录。

首次提交的请求形如以下 JSON。文件编号均为申请人通过真实上传接口取得的私有图片引用。

```json
{
  "requestId": "c3328bf2-a749-4a8b-84f7-1d14362f635a",
  "legalName": "虚构测试人",
  "identityFileIds": [1, 2],
  "housing": {
    "certificateFileIds": [3, 4],
    "certificateNumber": "虚构产权证号",
    "propertyLocation": "虚构路一号一栋二单元301室"
  }
}
```

`identityFileIds` 按人像面、国徽面排序，要求两张不同的 `OWNER_IDENTITY` 图片。产权证明为 1 至 10 张不同的 `PROPERTY_OWNERSHIP` 图片。两种用途都要求文件属于本人且处于 `PRIVATE / READY`。证号和坐落按证书原文填写，分别限 160 和 200 字。后续新增住房只传 `requestId`、`housing`，权利人姓名从该账号的已核实身份取得。

服务端先锁定申请人账号，再在同一数据库事务内写入两条待审申请。相同申请人使用同一 UUID 和相同材料重试，会返回原记录。复用标识但更换材料会收到 409。初次请求或追加请求中任一步写入失败，数据库会回滚本次事务。

两项人工审核各在提交事务结束后进行。审核都要求明确的通过或拒绝决定和原因，并禁止自审。身份审核通过时服务端用独立密钥计算临时输入的身份证号码摘要，核对稳定身份姓名。产权审核使用申请中保存的姓名和三项产权材料。完成后一项审核的事务会检查同申请人、同一组的两条结果，再一起写入 `owner_profile` 和 `user_role.OWNER`。其中一项仍待审、已拒绝或属于另一组时，账号均无法取得该授权。

### 迁移与历史数据

已有库先执行 [产权认证增量脚本](../infra/sql/migrate_owner_housing_application.sql)，再切换到新后端和前端。新库可直接使用 [完整建库脚本](../infra/sql/enjoy_rent_schema.sql)。增量仅新增一张 InnoDB 表，可重复执行。2026-11-30 已在项目开发库 `enjoy_rent` 执行，核验了 3 个业务唯一键、4 个外键及 4 个检查约束。

- 身份及其审核历史沿用 `owner_application` 和 `review_event`。新表 `owner_housing_application` 保存私有材料引用、证号、坐落、审核人员、时间和结论。
- 首套使用唯一外键 `identity_application_id` 关联身份申请。后续住房该列为空。申请人与请求标识组成唯一键，`rental_property_id` 的唯一约束保证一条产权认证最多创建一个出租房源。
- 历史已授权账号继续使用原有身份，新增住房走产权认证。旧待审身份记录由本人在新表单补齐材料，沿用原编号，在同一事务补建首套产权后进入双审。历史审核结果保留。

## 房源与出租对象

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | /api/properties | 匿名分页浏览已批准且已上架房源，支持city、rentalMode、q筛选 |
| GET | /api/properties/{id} | 匿名公开详情，非公开房源返回404 |
| POST | /api/owner/properties | OWNER创建本人房源草稿，成功201 |
| GET | /api/owner/properties | OWNER分页查询本人房源 |
| GET | /api/owner/properties/{id} | OWNER查询本人完整资料 |
| PUT | /api/owner/properties/{id} | OWNER保存新内容版本，需version及content |
| POST | /api/owner/properties/{id}/submit | OWNER提交当前草稿审核，需version |
| PUT | /api/owner/properties/{id}/publication | OWNER设置上下架，需version及published |
| GET | /api/owner/properties/{id}/revisions | OWNER分页查询本人历史版本 |
| GET | /api/admin/properties | ADMIN按status分页查询审核队列，默认PENDING |
| GET | /api/admin/properties/{id} | ADMIN查询完整审核资料 |
| GET | /api/admin/properties/{id}/revisions | ADMIN分页查询历史版本 |
| POST | /api/admin/properties/{id}/review | ADMIN审核，需version、approve及reason，禁止自审 |

公开列表默认每页12，其他列表默认10，最大50。管理接口由角色与对象归属共同保护，其他房东读取或修改私有房源返回404；未登录401，角色不足403。

创建整租草稿示例：

```json
{
  "rentalMode":"WHOLE",
  "title":"近地铁的明亮两居室",
  "city":"杭州",
  "district":"西湖区",
  "community":"测试小区",
  "address":"虚构街道1号",
  "description":"虚构房源，仅供开发验证",
  "ownershipFileId":3,
  "photoFileIds":[4],
  "units":[{"code":"WHOLE","name":"整套房屋","area":60.5,"monthlyRentFen":300000}]
}
```

新建出租草稿时，产权证明编号取所选已认证住房的第一张图片，详细地址沿用证载坐落。服务端锁定本人已通过且未绑定的产权记录，在草稿事务中建立一对一关联。已绑定房源沿用原证件及坐落，旧房源可在原坐落补换本人私有证明。1至10张互不重复的房源图片必须属于本人且用途为PUBLIC_IMAGE、PUBLIC、READY。公开图片在上传后即允许匿名访问，不能上传身份或产权材料到该用途。

WHOLE须且只能有一个code=WHOLE的对象；ROOM支持1至20个不同编码的房间，不能包含WHOLE。编码为1至24位大写字母、数字、下划线或短横线。面积0.1至10000平方米、最多两位小数；月租金1至100000000整数分。对象ID按房源与编码保持稳定，历史对象不删除。

当前不提供整租与分间模式切换。相同核实产权人及规范化地址有唯一约束，跨账号也不能重复创建同一地址的房源。地址规范化不能识别所有别名或虚假地址，管理员仍需对产权和同套住房进行人工核查；不能宣称已接入权威不动产数据库。

状态流程：DRAFT → PENDING → APPROVED/REJECTED。批准后由房东显式上架。拒绝后先修改保存新版本，再提交。审核中禁止编辑；修改已批准内容立即下架、回到DRAFT并新增不可变快照，重新审核后才能上架。房东及产权归属不可由请求更改。

修改请求：`{"version":当前并发版本,"content":完整房源内容}`。提交请求：`{"version":当前并发版本}`。上下架请求：`{"version":当前并发版本,"published":true}`。审核请求：`{"version":当前并发版本,"approve":true,"reason":"核验说明"}`。使用GET结果中的version，不用revisionNumber替代。所有修改持有数据库行锁并检查版本，陈旧页面返回409。

公开响应的address、ownershipFileId为null，history为空，且不返回核实姓名、证件摘要或产权材料。管理端可查看详细地址、证明和审核历史。房源响应统一使用ApiResponse，内容按纯文本展示。

## 数据与运行配置

脚本：`infra/sql/create_owner_catalog_tables.sql`。2026-11-14通过显式独立JDBC操作在本地Docker MySQL 8.4的enjoy_rent库创建并核验7张新表：verified_owner、owner_profile、owner_application、review_event、rental_property、rental_unit、property_revision。没有删除既有表或用户；不是应用启动迁移，没有引入Flyway。

开发身份摘要密钥已新建在忽略目录`.local/keys/owner-identity.key`，32字节且未输出或覆盖JWT密钥。app.owner.identity-key-file指向该文件，从项目根和backend运行均支持。生产必须显式提供OWNER_IDENTITY_KEY_FILE并安全挂载独立密钥；密钥丢失或随意更换会破坏身份去重，部署时须备份并限制访问，后续轮换需单独设计。

管理员单独授予：先注册指定账号，再由部署负责人检查并显式执行`infra/sql/grant_admin_role.sql.example`中的SQL。该模板未执行，本轮没有授予任何现有用户ADMIN，也不提供自助管理员注册。

## 验证与阶段边界

独立身份摘要测试、MockMvc权限/参数测试及真实MySQL事务测试覆盖申请材料、身份复用、拒绝重提、并发单次审核、角色和审核历史一起回滚、房源上下架、修改重新审核、版本冲突、私有字段隔离、稳定出租对象、同地址跨账号唯一和失效材料拒绝。

该组命令只运行列出的非 HTTP 测试。数据库测试使用随机账号及虚构记录并按外键顺序清理。此阶段不实现预约、租赁、账本、推广或真实支付；将来接入预约时必须在同一房源锁协议下检查当前批准版本与稳定对象，并补齐有效预约/租赁对结构调整的约束，不得仅靠前端按钮限制。

本轮明确选择9个不启动HTTP服务器的测试类共59项，58通过、1因Windows符号链接权限跳过；最后参数校验调整后对应新模块17项复验通过，JAR打包成功。

2026-11-14用户明确批准“允许临时启动并验收，结束关闭”后，显式运行OwnerCatalogLiveIT通过1项完整真实HTTP用例：实际multipart上传、私有读取权限、申请审核及OWNER角色即时生效、房源创建/审核/上架、公开字段隐藏、编辑下架、历史版本、旧版本冲突和退出失效。所有随机虚构数据、文件及独立Redis状态清理完成；测试进程21112退出，临时端口57630已释放，8088无监听。后端合计60项，59通过/1跳过。

前端范围和启动约定见[最小前端说明](frontend.md)。真实HTTP联调与生产部署的结果单独记录，不以MockMvc或模拟浏览器API测试替代。
