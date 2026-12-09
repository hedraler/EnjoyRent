# 创作者角色统一命名

2026-11-25：角色编码统一为 `CREATOR`，英文路径、字段和视角使用 `creator`，中文称为“创作者”。`TENANT`、`OWNER`、`ADMIN` 继续保留，同一账号仍可叠加角色。后续准入调整要求 `/api/creator/**` 和创作者工作台具有 `CREATOR`，身份开通独立于该命名空间，奖励金额不变。

## 当前接口与数据

| 项目 | 统一后的名称 |
| --- | --- |
| 身份申请和本人最新进度 | `POST /api/me/creator-enrollment`、`GET /api/me/creator-enrollment` |
| 本人创作者业务列表 | `perspective=creator` |
| 合作、奖励和推广来源的响应字段 | `creatorUserId` |
| 创作者档案表 | `creator_profile` |
| 合作、奖励参与人字段 | `creator_user_id` |
| 合作有效创作者生成列 | `active_creator` |
| 用户角色 | `CREATOR` |

前后端角色判断、DTO、SQL、接口说明、浏览器测试和ER图均使用上述名称。`promotion` 仍表示“推广”业务，不是角色名。

普通用户仍可发布普通帖子，并在 `/me` 管理本人内容。未开通时，更多菜单显示“申请成为创作者”，进入 `/creator-application`；开通后显示“创作者工作台”，在新标签页打开 `/creator`，保留原用户端页面。工作台采用独立固定导航，内容管理位于 `/creator/posts`，详见[创作者工作台](creator-workspace.md)。创作者工作台各栏目要求 `CREATOR`，直接输入地址的未开通用户会转到申请页。

## 创作者准入规则

用户在 `/creator-application` 填写创作署名，可选填个人简介。提交时须选用一份样稿，并主动同意仅推广获授权房源、不得代收租金或向租客收取看房费、核验后独立结算的规则。

- `GET /api/me/creator-enrollment` 返回本人的最新申请，首次申请前返回 `data: null`。署名可从账号昵称预填并修改。
- 选帖弹窗用 `GET /api/me/creator-enrollment/posts?page=1&size=10` 分页读取本人已发布的普通帖，供申请人预览和单选。原接口的可选 `q` 参数保留。
- `POST /api/me/creator-enrollment` 提交 `displayName`、可选的 `bio`、`agreeRules: true`、`sampleType` 和 `requestId`（UUID）。手写作品使用 `DRAFT`，正文 `draftBody` 必填、标题 `draftTitle` 选填，仅作审核材料。选择已有作品使用 `POST` 和 `postId`，服务端重新检查作者、公开状态及普通帖类型，保存投稿时的作品快照。先前保存的手写稿可随申请保存，供本人切回编辑。
- 提交成功后状态为 `PENDING`，账号保留原角色。同一提交重试使用相同 UUID。管理员通过 `GET /api/admin/creator-applications` 读取队列，通过 `GET /api/admin/creator-applications/{id}` 阅读选中作品，调用 `POST /api/admin/creator-applications/{id}/review` 作出决定。管理员不能审核自己的申请。
- 退回后状态为 `REJECTED`，申请人可查看原因、修改材料，重新确认规则并用新 UUID 提交。通过后状态为 `APPROVED`，在同一事务保存创作者档案并为申请人增加 `CREATOR`。之后的受保护请求从数据库读取最新角色。推广具体出租单元仍需另行获得对应房东授权。

`/api/creator/**` 在安全过滤链中统一要求 `CREATOR`，覆盖所有HTTP方法。未登录返回401，已登录但无角色返回403；仅有房东或管理员角色不会隐式放行。原 `POST /api/creator/enroll` 已移除，不保留免角色别名。

共享的 `/api/cooperations`、`/api/bookings`、`/api/rewards` 等路径继续按业务角色、查询视角和记录归属检查。

### 申请与审核验收（2026-12-02）

在真实 Edge 中，申请人先保存手写稿，再选择本人普通帖提交。管理员退回后，申请人刷新页面能看到退回原因和所选帖子，切回写作浮窗可继续编辑原稿。改稿重提并获批后，账号保留原角色，可以进入创作者工作台。接口测试另行验证了他人帖、隐藏帖、推广帖的拒绝，以及投稿后隐藏原帖时审核端仍可读取提交快照。

两端生产构建通过。后端和真实浏览器联合运行共 14 项，全部通过，跳过 0 项。独立运行的用户端单元测试通过 24 项，用户端入口和管理端审核的模拟接口浏览器回归分别通过 6 项和 4 项。联合运行结束后已清理随机数据库。

| 桌面尺寸 | 申请主页 | 写作浮窗 | 选帖浮窗 |
| --- | --- | --- | --- |
| 1440 × 960 | [主页](designs/enjoy-rent-creator-application-c-implemented-main-1440.png) | [现场写样稿](designs/enjoy-rent-creator-application-c-implemented-write-1440.png) | [选择普通帖](designs/enjoy-rent-creator-application-c-implemented-posts-1440.png) |
| 1280 × 900 | [主页](designs/enjoy-rent-creator-application-c-implemented-main-1280.png) | [现场写样稿](designs/enjoy-rent-creator-application-c-implemented-write-1280.png) | [选择普通帖](designs/enjoy-rent-creator-application-c-implemented-posts-1280.png) |

复核时使用 JDK 21、已安装依赖的两个前端、可用的浏览器和项目隔离测试配置。测试连接回环 MySQL 端口 13306，在随机数据库中加载完整建库脚本，Redis 会话使用独立前缀。从项目根目录运行：

```powershell
npm --prefix frontend-user run build
npm --prefix frontend-admin run build
mvn -f backend/pom.xml '-Dtest=CreatorEnrollmentLiveIT,WorkflowWebTest' '-Dcreator.browser=true' test
```

## 历史来源兼容

已接受预约和成交意向的来源快照属于历史权益，不因命名统一而重写。后端读取旧快照中的 `promoterUserId` 时映射为 `creatorUserId`，按创作者分页的查询兼容两种历史字段。新接口响应和新创建快照只使用 `creatorUserId`。旧名称仅保留在兼容读取、迁移脚本和旧结构测试材料中。

历史事件和历史用户内容也不批量改写。角色迁移保留原角色授予时间；若同一账号意外同时存在新旧两条同义角色，则合并为一条并保留较早时间。

## 显式数据库迁移

启用待审核申请前，在已有 `app_user`、`user_role`、`community_post` 和 `creator_profile` 的开发库安装 [创作者申请表](../infra/sql/create_creator_application.sql)。完整建库脚本和分模块推广脚本也包含该表。已授予的创作者角色和档案沿用原记录。

仍使用历史 `PROMOTER` 编码的数据库须先执行 `infra/sql/migrate_creator_role.sql` 对应的角色改名工具。

从项目根目录使用JDK21：

```powershell
# 仅编译，不启动后端。
mvn -f backend/pom.xml -DskipTests package

# Windows类路径分隔符为分号；MySQL驱动路径按本机实际位置填写。
java -cp "backend/target/classes;D:/maven3jar/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar" infra/scripts/MigrateCreatorRole.java check

# 先停止旧后端，再执行迁移。
java -cp "backend/target/classes;D:/maven3jar/repository/com/mysql/mysql-connector-j/9.7.0/mysql-connector-j-9.7.0.jar" infra/scripts/MigrateCreatorRole.java install
```

工具只操作固定的本机 `enjoy_rent`，仅读取 `.env` 中的数据库名与管理密码，不输出秘密。工具检查旧、新及中间结构，重复执行只校验或继续未完成步骤；遇到新旧表并存或非预期约束时停止。

迁移原位改名并保留主键、外键、合作唯一约束和金额。MySQL更改字段名时，生成列表达式及相关CHECK约束需要同步调整，本次在同一条合作表ALTER中处理。[MySQL官方说明](https://dev.mysql.com/doc/refman/8.4/en/alter-table.html)

完成迁移后，后端与两个前端应同步使用新构建，不能继续运行旧字段版本的后端。用户重新登录或刷新个人信息后，角色列表显示 `CREATOR`；前端入口显示仍以最新 `/api/me` 为准。后端启动与真实HTTP联调继续遵守项目的明确授权约定。
