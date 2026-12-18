# JWT 认证接口

文件上传与授权读取接口另见[文件模块说明](files.md)，认证仍沿用本文的Authorization Bearer方案。

双凭证方案于 2026-11-12 确认。2026-12-16 更新本机启动和会话复验。开发基础地址为 `http://127.0.0.1:8088`，隔离浏览器联调用 18088。两者使用独立签发者、受众和 Redis 会话空间。

## 认证约定

- 按用户确认采用双Token主动携带方案：登录和刷新均在JSON中返回`accessToken`与`refreshToken`，浏览器客户端将二者保存到localStorage。
- Access Token使用RSA/RS256签名，默认15分钟；业务请求只接受`Authorization: Bearer <accessToken>`，不接受URL参数或Cookie凭证。
- Refresh Token由登录标识和256位随机秘密组成，不是JWT；仅通过刷新、退出接口的JSON请求体传递。Redis仅保存其SHA-256哈希。
- 一次登录最长有效期默认7天；刷新不延长这个绝对期限。每次刷新轮换Refresh Token，客户端必须同时更新两个Token。
- 旧Refresh Token重用会撤销整个登录，该次登录签发的Access Token随即失效。前端必须协调并发刷新，包括多个标签页；刷新响应丢失后不要盲目重试旧凭证，应重新登录。
- 每次业务请求都检查Redis登录状态和数据库最新账号、角色。退出立即失效，账号禁用和角色撤销立即生效，因此不是完全无状态认证。
- 不创建HttpSession，不使用Spring Session，不设置或读取认证Cookie。已移除CSRF接口和相关配置，所有凭证由客户端主动提交。
- 当前仓库没有前端工程；后端已实现上述协议。localStorage读写与请求拦截器需要在前端接入时实现，不宣称浏览器存储已自动完成。
- localStorage可被同源JavaScript读取。前端接入时必须防范XSS，Token不得写入URL、日志、页面模板或错误报告。生产全部请求使用HTTPS。
- 目前不开放跨源CORS，前端使用同源入口或Vite开发代理。

## 接口清单

| 方法 | 路径 | 请求与权限 | 成功结果 |
| --- | --- | --- | --- |
| POST | /api/auth/register | JSON用户名、密码，无需登录 | 201，账号及默认TENANT角色 |
| POST | /api/auth/login | JSON用户名、密码，无需CSRF、Cookie或Access Token | 200，双Token及用户信息 |
| POST | /api/auth/refresh | JSON中的refreshToken，无需有效Access Token | 200，新双Token及用户信息 |
| POST | /api/auth/logout | JSON中的refreshToken，无需有效Access Token | 200，撤销所提交凭证对应的登录 |
| GET | /api/me | Authorization Bearer请求头 | 200，当前账号及最新角色 |

获取Token使用`POST /api/auth/login`，不另设同义`/token`接口。注册成功不自动登录。旧`GET /api/auth/csrf`已删除，无需再调用。

## 登录和业务请求

登录请求：

```http
POST /api/auth/login
Content-Type: application/json
```

```json
{
  "username": "tenant_demo",
  "password": "RentDemo123!"
}
```

登录、刷新成功响应结构：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "accessToken": "实际JWT",
    "refreshToken": "实际刷新凭证",
    "tokenType": "Bearer",
    "expiresIn": 900,
    "user": {
      "id": 1,
      "username": "tenant_demo",
      "roles": ["TENANT"]
    }
  }
}
```

业务请求：

```http
GET /api/me
Authorization: Bearer <accessToken>
```

`expiresIn`为Access Token有效期秒数。认证接口直接返回`ApiResponse`格式的JSON，缓存响应头使用Spring Security默认配置，不发送`Set-Cookie`。

## 刷新和退出

刷新请求：

```http
POST /api/auth/refresh
Content-Type: application/json
```

```json
{
  "refreshToken": "当前保存的刷新凭证"
}
```

无需请求头中的Access Token。认证端点不消费Authorization，前端残留的过期Access Token不会阻断刷新。

成功后同时替换本地保存的两个Token。普通业务请求不携带Refresh Token。

退出请求：

```http
POST /api/auth/logout
Content-Type: application/json
```

```json
{
  "refreshToken": "当前保存的刷新凭证"
}
```

退出成功时返回 `{"code":0,"message":"成功","data":null}`。客户端核对退出对象仍为本页的登录后，才删除 localStorage 中的两个凭证。已失效的凭证可重复退出，缺少请求体或空凭证返回 400。

同一个账号也可能有不同的登录。刷新凭证由登录标识、点号及随机部分组成，正常轮换只换随机部分。前端退出时核对页面、点击瞬间和获取跨标签锁后的账号及登录标识。若只是轮换，使用新凭证退出。若已经重新登录，旧动作停止并提示「登录状态已变化」。请求发出后再发生登录变化时，迟到回执也不会清理新登录或触发退出导航。前端的检查只用于避免旧操作误用新会话，认证与撤销由服务端执行。

每次登录产生独立的登录记录。退出只撤销所提交刷新凭证对应的登录，不自动撤销其他设备登录。重新登录前需要撤销旧登录时，客户端先调用退出接口。全部设备退出、账号找回和修改密码不在本次实现范围内。

## 前端接入约定

成功登录或刷新后，可将两个值作为一个对象更新，避免只替换其中一个：

```javascript
localStorage.setItem("enjoy-rent.tokens", JSON.stringify({
  accessToken: data.accessToken,
  refreshToken: data.refreshToken
}));
```

`data`指统一响应中的`data`对象。请求拦截器只向本项目API添加Access Token，不向其他域名转发凭证；刷新接口单独提交Refresh Token。刷新失败后清理本地凭证并回到登录页，避免401无限重试。

Apifox无需保留Cookie：直接登录，复制返回的Access Token访问`/api/me`，复制Refresh Token调用刷新或退出即可。刷新后保存最新返回值。

## 错误响应

| HTTP | code | 含义 |
| --- | --- | --- |
| 400 | 40001 | 请求体缺失、JSON或参数不合法 |
| 401 | 40101 | 缺少、无效、过期或已撤销的Access Token |
| 401 | 40102 | 用户名或密码错误，停用账号返回相同提示 |
| 401 | 40103 | 刷新凭证无效、过期、重用或登录已撤销 |
| 403 | 40301 | 当前角色无权操作 |
| 409 | 40901 | 用户名已存在 |
| 429 | 42901 | 登录限流：每连接地址每分钟60次，同地址同账号每分钟10次 |
| 503 | 50301 | MySQL、Redis 或本应用主节点许可不可用时，登录需等待恢复 |

刷新和退出的`refreshToken`必填，最大256字符。凭证请求和响应DTO的`toString()`均隐藏Token。

登录限流不信任客户端自行提交的`X-Forwarded-For`；上线反向代理后需按可信代理边界调整真实来源地址解析。

## 密钥与启动

本机密钥在 `.local/keys/jwt-private.pem` 和同目录 `jwt-public.pem`，已被 Git 忽略。Java 应用只读取密钥。Windows 默认启动脚本在两份文件都不存在、目录为默认目录且产权身份检查通过时调用密钥生成工具。若只缺一个文件，脚本会中止，请恢复原配对文件。

初次配置可从项目根目录运行一键脚本。仅在全新环境确实需要单独建密钥时，使用 JDK 21 运行 `java infra/scripts/GenerateJwtKeys.java`。工具不会覆盖已有文件。

```powershell
.\infra\scripts\Start-Dev.ps1 -WithTestBackend
.\infra\scripts\Check-Infra.ps1 -IncludeApplications -WithTestBackend
```

日常运行见[Windows 部署指南](Windows本地开发环境部署指南.md)。IDE 启动还需要配置业务账号、主节点许可、产权身份密钥、文件目录和消息参数，避免与脚本启动的实例占用同一端口。生产独立生成并挂载密钥，不复用开发密钥。

生产启用`prod`，提供`JWT_KEY_DIRECTORY`（建议绝对路径）、`JWT_KEY_ID`、`JWT_ISSUER`、`JWT_AUDIENCE`及数据库凭据，入口使用HTTPS。原`secure-cookies`属性已删除。

当前应用验证一组 RSA 密钥。重叠轮换需另行增加多公钥验证。Redis 是认证的必要依赖。已在本机隔离拓扑验证 Sentinel 自动选主、旧许可拒绝、客户端重连及显式签发。主节点切换后应用会等待授权，恢复代变更时旧登录失效。健康组须同时满足 `db`、`redis`、`cachePermit` 为 UP。详见[故障复验与恢复](Docker中间件部署与维护.md#redis-选主与许可)。单机演练不能证明跨机器容灾。

## 验证方式

```powershell
. .\infra\scripts\Common.ps1
Use-DevJava
mvn.cmd -B -ntp -f backend/pom.xml test
mvn.cmd -B -ntp -f backend/pom.xml "-Dtest=AuthLiveIT,RedisLoginSessionStoreIT" test
node.exe frontend-user/e2e/windows-session-live.mjs
```

默认测试使用真实RSA签名与MVC安全链，数据库和登录存储在Web测试中使用隔离替身。覆盖双Token JSON返回、无Cookie/CSRF登录、必填请求体校验、错误凭证来源拒绝、刷新轮换与重放、退出失效、账号权限及基础设施故障。

显式集成测试使用无Cookie管理器的真实HTTP客户端、本机MySQL和Redis。读取本地`.env`中的MySQL变量仅用于进程内连接，不输出凭据；随机测试账号和独立Redis命名空间在结束后清理。

双标签脚本需要 Edge、两个前端依赖和 18088 演示应用，依次使用 5273、5274。先核对退出后的旧登录为 401，再核对另一标签的新登录为 200。另一次让退出等待 Web Lock，等同一账号重新登录后释放锁，核对退出请求为零，两个有效登录仍为 200，最后主动退出本次所有会话并逐个核对 401。详细步骤见[项目演示](项目演示操作指南.md#同一浏览器的两个标签)。

2026-11-12 阶段性验证中 15 项普通测试和 5 项真实 HTTP、MySQL、Redis 测试通过。当前各轮统计见[完整测试验收报告](完整测试验收报告.md)。生产部署与容量验收另行安排。
