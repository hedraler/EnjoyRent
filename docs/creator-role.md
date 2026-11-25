# 创作者角色统一命名

2026-11-25：角色编码统一为 `CREATOR`，英文路径、字段和视角使用 `creator`，中文称为“创作者”。`TENANT`、`OWNER`、`ADMIN` 继续保留，同一账号仍可叠加角色。后续准入调整要求 `/api/creator/**` 和创作者工作台具有 `CREATOR`，身份开通独立于该命名空间，奖励金额不变。

## 当前接口与数据

| 项目 | 统一后的名称 |
| --- | --- |
| 身份开通 | `POST /api/me/creator-enrollment` |
| 本人创作者业务列表 | `perspective=creator` |
| 合作、奖励和推广来源的响应字段 | `creatorUserId` |
| 创作者档案表 | `creator_profile` |
| 合作、奖励参与人字段 | `creator_user_id` |
| 合作有效创作者生成列 | `active_creator` |
| 用户角色 | `CREATOR` |

前后端角色判断、DTO、SQL、接口说明、浏览器测试和ER图均使用上述名称。`promotion` 仍表示“推广”业务，不是角色名。

普通用户仍可发布普通帖子，并在 `/me` 管理本人内容。未开通时，更多菜单显示“申请成为创作者”，进入 `/creator-application`；开通后显示“创作者工作台”。创作者工作台各栏目要求 `CREATOR`，直接输入地址的未开通用户会转到申请页。

## 创作者准入规则

`POST /api/me/creator-enrollment` 只要求有效登录，提交展示名称、简介及 `agreeRules=true` 后为本人幂等增加 `CREATOR`，保留已有角色，当前无需人工审批。前端开通成功后重新读取 `/api/me`，确认角色再进入推广合作页；不能仅在本地追加角色。

`/api/creator/**` 在安全过滤链中统一要求 `CREATOR`，覆盖所有HTTP方法。未登录返回401，已登录但无角色返回403；仅有房东或管理员角色不会隐式放行。原 `POST /api/creator/enroll` 已移除，不保留免角色别名。

共享的 `/api/cooperations`、`/api/bookings`、`/api/rewards` 等路径不迁移，继续按业务角色、查询视角和记录归属检查。创作者角色本身不授予其他账号的数据权限，既有服务层角色和归属校验保留。此次准入调整无需数据库迁移。

## 历史来源兼容

已接受预约和成交意向的来源快照属于历史权益，不因命名统一而重写。后端读取旧快照中的 `promoterUserId` 时映射为 `creatorUserId`，按创作者分页的查询兼容两种历史字段。新接口响应和新创建快照只使用 `creatorUserId`。旧名称仅保留在兼容读取、迁移脚本和旧结构测试材料中。

历史事件和历史用户内容也不批量改写。角色迁移保留原角色授予时间；若同一账号意外同时存在新旧两条同义角色，则合并为一条并保留较早时间。

## 显式数据库迁移

新库使用已更新的建表SQL。既有数据库须执行 `infra/sql/migrate_creator_role.sql` 对应的显式工具；应用启动不会自动迁移。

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
