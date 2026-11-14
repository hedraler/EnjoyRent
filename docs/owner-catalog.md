# 房东认证、房源与出租对象

模块日期：2026-11-14。基础地址沿用`http://127.0.0.1:8088`，认证协议见[JWT说明](auth-jwt.md)，图片协议见[文件说明](files.md)。

## 房东认证

| 方法 | 路径 | 权限与结果 |
| --- | --- | --- |
| POST | /api/owner-applications | 已登录用户提交本人申请；成功201 |
| GET | /api/owner-applications | 分页查询本人申请及审核历史 |
| GET | /api/admin/owner-applications | ADMIN分页查询申请队列，status默认PENDING |
| POST | /api/admin/owner-applications/{id}/review | ADMIN审核，通过或拒绝，必须填写原因，禁止自审 |

列表使用`page`（默认1）、`size`（默认10，最大50）；状态支持PENDING、APPROVED、REJECTED。

提交示例（使用本人以OWNER_IDENTITY用途上传的就绪私有图片）：

```json
{"legalName":"虚构测试人","identityFileIds":[1,2]}
```

材料为1至3张互不重复的图片。姓名最长80字符；用户不能指定申请人、角色或核实身份ID。待审或已通过的账号不能重复提交，拒绝后可以新建申请，旧申请与审核记录保留。

审核示例（号码只作虚构格式示例，不代表证件核验通过）：

```json
{"approve":true,"reason":"已人工核对身份材料和姓名","identityNumber":"000000000000000000"}
```

拒绝时`approve=false`，仍必须填写`reason`，无需号码。当前仅支持大陆18位身份证号码的输入格式；格式检查不替代真实性、有效性与姓名核验，不接入第三方实名认证服务。

号码只在审核请求内存中临时使用，后端以独立32字节密钥计算HMAC-SHA256；数据库不保存原始号码，不向API返回摘要。不能对请求体记录原始日志，审核DTO的toString已隐藏号码。相同核实号码跨账号复用verified_owner_id，姓名不同则冲突并要求人工核查。之后奖励去重应使用该稳定ID，不能只用账号ID。

审核使用行锁，批准时账号身份关联、OWNER角色、申请状态和审核事件共同提交。并发重复审核返回409，不重复授予身份；已有身份不支持在本阶段自行修改。申请人和管理员响应禁止缓存。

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

产权证明必须属于本人且用途为PROPERTY_OWNERSHIP、PRIVATE、READY。1至10张互不重复的房源图片必须属于本人且用途为PUBLIC_IMAGE、PUBLIC、READY。公开图片在上传后即允许匿名访问，不能上传身份或产权材料到该用途。

WHOLE须且只能有一个code=WHOLE的对象；ROOM支持1至20个不同编码的房间，不能包含WHOLE。编码为1至24位大写字母、数字、下划线或短横线。面积0.1至10000平方米、最多两位小数；月租金1至100000000整数分。对象ID按房源与编码保持稳定，历史对象不删除。

当前不提供整租与分间模式切换。相同核实产权人及规范化地址有唯一约束，跨账号也不能重复创建同一地址的房源。地址规范化不能识别所有别名或虚假地址，管理员仍需对产权和同套住房进行人工核查；不能宣称已接入权威不动产数据库。

状态流程：DRAFT → PENDING → APPROVED/REJECTED。批准后由房东显式上架。拒绝后先修改保存新版本，再提交。审核中禁止编辑；修改已批准内容立即下架、回到DRAFT并新增不可变快照，重新审核后才能上架。房东及产权归属不可由请求更改。

修改请求：`{"version":当前并发版本,"content":完整房源内容}`。提交请求：`{"version":当前并发版本}`。上下架请求：`{"version":当前并发版本,"published":true}`。审核请求：`{"version":当前并发版本,"approve":true,"reason":"核验说明"}`。使用GET结果中的version，不用revisionNumber替代。所有修改持有数据库行锁并检查版本，陈旧页面返回409。

公开响应的address、ownershipFileId为null，history为空；不返回核实姓名、证件摘要或产权材料。管理端可查看详细地址、证明和审核历史。所有房源响应no-store；内容只按纯文本展示，不支持HTML描述。

## 数据与运行配置

脚本：`infra/sql/create_owner_catalog_tables.sql`。2026-11-14通过显式独立JDBC操作在本地Docker MySQL 8.4的enjoy_rent库创建并核验7张新表：verified_owner、owner_profile、owner_application、review_event、rental_property、rental_unit、property_revision。没有删除既有表或用户；不是应用启动迁移，没有引入Flyway。

开发身份摘要密钥已新建在忽略目录`.local/keys/owner-identity.key`，32字节且未输出或覆盖JWT密钥。app.owner.identity-key-file指向该文件，从项目根和backend运行均支持。生产必须显式提供OWNER_IDENTITY_KEY_FILE并安全挂载独立密钥；密钥丢失或随意更换会破坏身份去重，部署时须备份并限制访问，后续轮换需单独设计。

管理员单独授予：先注册指定账号，再由部署负责人检查并显式执行`infra/sql/grant_admin_role.sql.example`中的SQL。该模板未执行，本轮没有授予任何现有用户ADMIN，也不提供自助管理员注册。

## 验证与阶段边界

独立身份摘要测试、MockMvc权限/参数测试及真实MySQL事务测试覆盖申请材料、身份复用、拒绝重提、并发单次审核、角色和审核历史一起回滚、房源上下架、修改重新审核、版本冲突、私有字段隔离、稳定出租对象、同地址跨账号唯一和失效材料拒绝。

只运行明确列出的非HTTP服务器测试；AuthLiveIT仍须启动批准。数据库测试使用随机账号及虚构记录并按外键顺序清理。此阶段不实现预约、租赁、账本、推广或真实支付；将来接入预约时必须在同一房源锁协议下检查当前批准版本与稳定对象，并补齐有效预约/租赁对结构调整的约束，不得仅靠前端按钮限制。

本轮明确选择9个不启动HTTP服务器的测试类共59项，58通过、1因Windows符号链接权限跳过；最后参数校验调整后对应新模块17项复验通过，JAR打包成功。

2026-11-14用户明确批准“允许临时启动并验收，结束关闭”后，显式运行OwnerCatalogLiveIT通过1项完整真实HTTP用例：实际multipart上传、私有读取权限、申请审核及OWNER角色即时生效、房源创建/审核/上架、公开字段隐藏、编辑下架、历史版本、旧版本冲突和退出失效。所有随机虚构数据、文件及独立Redis状态清理完成；测试进程21112退出，临时端口57630已释放，8088无监听。后端合计60项，59通过/1跳过；此次许可不代表后续常驻或再次启动已获批准。

前端范围和启动约定见[最小前端说明](frontend.md)。真实HTTP联调与生产部署的结果单独记录，不以MockMvc或模拟浏览器API测试替代。
