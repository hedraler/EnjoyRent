# 个人资料页交付与验收

2026 年 12 月 8 日，按[方案 A 调整稿](designs/personal-profile/a-expanded-desktop.png)实现 `/me/profile`。截图使用隔离测试账号和实际上传的 JPEG 文件。页面从当前账号读取资料。

## 页面与接口

- 从「更多 → 个人资料」进入。`/me/settings` 和 `/service?tab=profile` 仍跳转到同一页。
- 编辑公开头像、展示名称和简介时，右侧名片立即更新。「查看访客视角」可预览尚未保存的公开资料。点击「保存修改」才上传所选头像并写入账号。
- `GET /api/profile` 与 `PUT /api/profile` 均从登录凭证确定本人。写入成功会返回已保存的资料。新客户端可用空字符串清除邮箱或联系方式。旧客户端只提交名称、简介时，会保留原头像、邮箱和联系方式。
- 展示名称必填，最多 40 个 Unicode 码点。简介可留空，最多 500 个码点。联系方式是一个可选字段，可填手机号或微信号。只允许引用本人已就绪的 `PUBLIC_IMAGE` 文件。没有头像的账号保留登录名首字头像。
- 公开主页 `/api/users/{id}/home` 返回头像、展示名称、简介和使用年限。公开作者接口 `/api/users/{id}/profile` 及帖子、评论的作者结构也可返回头像。以上公开响应均不包含邮箱、联系方式或准确注册日期。字段见 [OpenAPI](apifox/enjoy-rent.openapi.json)。
- 服务端将 `app_user.created_at` 转为上海日历日期，按满周年计算。未满一年显示「加入未满 1 年」。2 月 29 日注册的账号在平年 3 月 1 日满周年。资料更新不能改变登录名、账号 ID、注册时间或使用年限。

## 数据库迁移

既有库在部署后端前执行一次 [migrate_personal_profile.sql](../infra/sql/migrate_personal_profile.sql)。它对 `user_profile` 执行一条 `ALTER TABLE`，新增三个可空列。`avatar_file_id` 外键指向既有 `file_object.id`，`email` 为 `VARCHAR(254)`，`contact` 为 `VARCHAR(100)`。旧资料无需补值，不改变 `app_user`。

新建库可用 [enjoy_rent_schema.sql](../infra/sql/enjoy_rent_schema.sql)。使用分模块初始化时，先建文件表，再执行 [create_support_tables.sql](../infra/sql/create_support_tables.sql)。两种新建方式均已包含新列，不需再跑增量迁移。

本次仅在 `192.168.100.90` 的随机测试库验证了旧库迁移和新库初始化。验收结束后清理了测试库及本轮 Redis 键，未更改共享开发库。

## 实测结果

| 检查 | 实测结果 |
| --- | --- |
| 真实保存与重读 | 通过真实登录、JPEG 上传和资料接口完成更换头像。刷新、退出后重新登录，头像文件 ID、名称、简介、邮箱和微信号均与保存值一致。另验手机号、清空与旧客户端更新。 |
| 隐私及权限 | 未登录读取本人接口返回 401。另一账号添加 `userId` 参数仍只读到自己。匿名和已登录访客的公开响应中均无两个私密字段。匿名读取帖子卡片和评论作者时也只有公开字段。引用他人图片、私有身份证材料或不存在的文件均返回 400，原资料不变。 |
| 周年与旧账号 | 通过真实接口核对第二个周年前一天为 1 年、周年当天为 2 年。固定时刻测试覆盖上海零点及闰日。浏览器核对新账号的首字头像与「加入未满 1 年」。 |
| 旧数据升级 | 在旧结构中预置一条资料再执行迁移。账号 ID、注册时间、昵称、简介、资料更新时间逐项相同，新列均为 NULL。 |
| 桌面与交互 | 在 1440 × 900 下，左栏起点约为 (268, 204)，右栏起点约为 (961, 204)。1280 × 900 下仍左右并排。两个尺寸均无横向溢出，保存按钮在首屏内。访客浮窗可按 Esc 关闭并将焦点还给触发按钮。 |
| 菜单与订单 | 浏览器回归覆盖个人资料入口、旧设置跳转、业务通知深链与订单内争议操作。「帮助与申诉」未恢复。 |

[1440 × 900 编辑页](personal-profile-implemented.png) · [1280 × 900 编辑页](personal-profile-1280.png) · [匿名访客看到的主页](personal-profile-visitor.png)

## 复现

从仓库根目录，在已配置依赖及隔离测试凭据的开发机执行。先构建前端。最后一条命令启动随机端口的真实 Spring 应用和 Vite 预览，使用无头浏览器完成保存、重新登录及匿名访问，不模拟资料接口。

```powershell
npm.cmd --prefix frontend-user test
npm.cmd --prefix frontend-user run build
npm.cmd --prefix frontend-user run test:e2e -- user-shell.spec.ts user-home.spec.ts post-comments.spec.ts owner-workspace.spec.ts:516 owner-reception.spec.ts:351

$env:JAVA_HOME='D:/JDK/jdk-21.0.9+10'
$env:Path="$env:JAVA_HOME/bin;$env:Path"
mvn -o -f backend/pom.xml `
  '-Dtest=MembershipAgeTest,UserHomeWebTest,UserHomePersistenceIT,PersonalProfileHttpIT,PostCommentWebTest,PostCommentPersistenceIT' `
  '-Dtest.mysql.host=192.168.100.90' '-Dspring.data.redis.host=192.168.100.90' `
  '-Dspring.data.redis.port=16379' '-Dtest.profile.browser=true' '-DargLine=-XX:ActiveProcessorCount=4' clean test
```

后端针对性测试 18 项全部通过，包含上述真实 HTTP 与浏览器联调。前端生产构建通过，Vitest 28 项全部通过。独立运行的 Playwright 页面回归使用模拟业务接口，28 项全部通过。Maven 结果位于 `backend/target/surefire-reports`，真实浏览器输出位于 `.local/personal-profile-browser.log`。
