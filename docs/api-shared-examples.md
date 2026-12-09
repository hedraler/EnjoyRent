# 共享 API 文档示例

本文件先整理五个没有角色专属路径前缀的查询接口：合作列表、预约列表、成交意向列表、奖励列表、合同列表。内容依据当前工程实现核对，描述现有行为，不代表未来接口拆分方案。

## 阅读约定

- 示例中的账号、编号、地址及业务记录均为虚构。五个成功响应使用同一组示例关系：房东 `10`、租客 `20`、创作者 `30`、出租单元 `101`，展示到场后、合同待租客签署时的业务快照。
- 角色统一写作 `tenant`（租客）、`owner`（房东）、`creator`（创作者）、`admin`（管理员）。同一账号可以拥有多种角色。
- 金额字段以 `Fen` 结尾时，单位均为**分**，`100` 分等于 `1` 元。整数类型使用 `integer` 表示，其中业务 ID、金额和版本号由后端使用长整数承载。
- 时间戳使用 ISO 8601 格式，例如 `2026-11-25T03:00:00Z`，`Z` 表示 UTC。日期字段使用 `YYYY-MM-DD`。前端显示时间时可转换为北京时间。
- 五个接口均使用 `GET`，**没有请求体**，输入通过请求头和 URL 查询参数传入。示例中的 `<access_token>` 是占位符。
- 五个列表均按记录 `id` 降序分页。没有符合条件的记录时，返回 HTTP `200`，`items` 为 `[]`，`total` 为 `0`。
- 各接口“记录字段”表的路径相对于 `data.items[]`；例如 `id` 表示 `data.items[].id`，`source.touchId` 表示 `data.items[].source.touchId`。

## 当前通用认证方案

这些接口都要求 `Authorization: Bearer <access_token>`。Spring Security 先校验 JWT，再检查 Redis 登录会话是否有效、数据库账号是否启用，并从数据库加载该账号的**当前角色**。业务层使用认证对象中的用户 ID 检查数据归属。

`perspective` 仅用于选择查询视角，不会赋予角色，也不能指定查询其他用户。显式选择房东或创作者视角时，业务层还会检查相应角色；租客视角当前按登录用户 ID 筛选，没有额外的 `tenant` 角色断言。省略视角时的权限因接口而异，见各节说明。

当前用户端按所在工作台显式传入 `perspective`。管理端的预约、意向、奖励、合同列表省略该参数，由后端识别 `admin` 并返回全量队列。合作列表没有这种管理员全量分支。

## 查询合作列表

### 接口与业务含义

**`GET /api/cooperations`**

查询本人参与的房东与创作者推广合作，包括出租单元、到场奖励报价、成交奖励报价、服务费、实得金额、有效期和合作状态。列表展示合作约定，不表示奖励已经产生或到账。

**涉及角色：** `owner`、`creator`。`admin` 在此接口没有额外的全量查询权限。

### 当前鉴权方案

先执行通用 JWT、会话和账号检查，再按以下规则筛选：

| 查询方式 | 额外角色要求 | 返回范围 |
| --- | --- | --- |
| `perspective=owner` | 当前账号具有 `owner` | `ownerUserId` 等于登录用户 ID 的合作 |
| `perspective=creator` | 当前账号具有 `creator` | `creatorUserId` 等于登录用户 ID 的合作 |
| 省略或传空 `perspective` | 无额外角色断言 | 本人为房东或创作者的合作并集 |

`admin` 也遵循这张表；仅拥有管理员角色不会获得其他人的合作记录。

### 输入示例

以下示例由创作者账号 `30` 发起：

```http
GET /api/cooperations?perspective=creator&page=1&size=10 HTTP/1.1
Authorization: Bearer <access_token>
Accept: application/json
```

| 参数 | 位置 | 类型 | 必填 | 默认值 | 含义与限制 |
| --- | --- | --- | --- | --- | --- |
| `Authorization` | Header | string | 是 | 无 | 登录接口获得的访问令牌，格式为 `Bearer <access_token>` |
| `Accept` | Header | string | 否 | 无 | 示例声明希望接收 `application/json` |
| `perspective` | Query | string | 否 | 空字符串 | 支持 `owner`、`creator`；省略或为空时合并本人参与的合作 |
| `page` | Query | integer | 否 | `1` | 页码，从 `1` 开始，范围 `1–10000` |
| `size` | Query | integer | 否 | `10` | 每页数量，范围 `1–50` |

此接口不接收请求体，也没有用户 ID、状态或搜索词查询参数。

### 输出示例

HTTP `200 OK`：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "items": [
      {
        "id": 300,
        "unitId": 101,
        "ownerUserId": 10,
        "creatorUserId": 30,
        "arrivalFen": 2000,
        "arrivalFeeFen": 12,
        "arrivalNetFen": 1988,
        "dealFen": 100000,
        "dealFeeFen": 600,
        "dealNetFen": 99400,
        "feePerMille": 6,
        "rulesVersion": "2026-11-independent",
        "expiresAt": "2026-12-31T15:59:59Z",
        "status": "ACTIVE",
        "version": 1,
        "reason": "同意本次推广合作"
      }
    ],
    "page": 1,
    "size": 10,
    "total": 1
  }
}
```

### 输出外层字段

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `code` | integer | 业务状态码，`0` 表示成功 |
| `message` | string | 结果说明，成功时为 `成功` |
| `data` | object | 本次查询的分页结果 |
| `data.items` | array<object> | 当前页的合作记录 |
| `data.page` | integer | 当前页码 |
| `data.size` | integer | 本次每页数量上限，不是当前页实际条数 |
| `data.total` | integer | 当前鉴权及查询范围内的总记录数，不是总页数 |

### 合作记录字段

| 字段 | 类型 | 可为 null | 含义 |
| --- | --- | --- | --- |
| `id` | integer | 否 | 合作 ID |
| `unitId` | integer | 否 | 出租单元 ID；整租或分间出租的具体可租对象 |
| `ownerUserId` | integer | 否 | 合作中房东的用户 ID |
| `creatorUserId` | integer | 否 | 合作中创作者的用户 ID |
| `arrivalFen` | integer | 否 | 单次符合规则的到场奖励总额，示例为 `20.00` 元 |
| `arrivalFeeFen` | integer | 否 | 到场奖励对应的平台服务费，示例为 `0.12` 元 |
| `arrivalNetFen` | integer | 否 | 到场奖励扣除服务费后的创作者实得，示例为 `19.88` 元 |
| `dealFen` | integer | 否 | 单次符合规则的成交奖励总额，示例为 `1000.00` 元 |
| `dealFeeFen` | integer | 否 | 成交奖励对应的平台服务费，示例为 `6.00` 元 |
| `dealNetFen` | integer | 否 | 成交奖励扣除服务费后的创作者实得，示例为 `994.00` 元 |
| `feePerMille` | integer | 否 | 千分比费率；当前为 `6`，即千分之六、`0.6%` |
| `rulesVersion` | string | 否 | 合作采用的推广规则版本 |
| `expiresAt` | string<date-time> | 否 | 合作有效期截止时间 |
| `status` | string | 否 | 合作状态，取值见下表 |
| `version` | integer | 否 | 当前合作的并发控制版本；后续接受、拒绝、撤销等操作使用，查询时不需传入 |
| `reason` | string | 否 | 接受、拒绝或撤销等操作记录的原因；尚无原因时可为空字符串 |

| `status` | 含义 |
| --- | --- |
| `PENDING` | 待房东决定 |
| `ACTIVE` | 合作已接受并生效 |
| `REJECTED` | 合作已拒绝 |
| `REVOKED` | 合作已撤销 |
| `EXPIRED` | 合作已过期 |

读取时，若 `PENDING` 或 `ACTIVE` 记录已超过 `expiresAt`，响应会将状态显示为 `EXPIRED`。到场奖励和成交奖励独立计算，服务费按分四舍五入，实得为总额减去服务费。

### 典型失败响应

已登录但不具备 `creator`，仍请求 `perspective=creator`，返回 HTTP `403 Forbidden`：

```json
{
  "code": 40301,
  "message": "无权访问",
  "data": null
}
```

错误字段及通用错误见文末。本接口不支持的视角返回 HTTP `400`、`code=40001`、`message=合作视角不合法`。

## 查询预约列表

### 接口与业务含义

**`GET /api/bookings`**

查询看房预约及进度，包括预约双方、看房时间、预约款状态、到场时间以及固定的推广来源。租客用于查看自己的看房安排，房东用于管理预约，创作者用于查看归因到自己的预约，管理员用于查看全量队列。

**涉及角色：** `tenant`、`owner`、`creator`、`admin`。

### 当前鉴权方案

先执行通用认证，再按以下规则筛选：

| 查询方式 | 额外角色要求 | 返回范围 |
| --- | --- | --- |
| `perspective=tenant` | 无额外 `tenant` 角色断言 | `tenantUserId` 等于登录用户 ID 的预约 |
| `perspective=owner` | 当前账号具有 `owner` | `ownerUserId` 等于登录用户 ID 的预约 |
| `perspective=creator` | 当前账号具有 `creator` | 固定推广来源中的 `creatorUserId` 等于登录用户 ID 的预约 |
| 省略或传空，且具有 `admin` | 当前账号具有 `admin` | 全部预约 |
| 省略或传空，且不具有 `admin` | 无额外角色断言 | 本人为租客、房东或固定来源创作者的预约并集 |

创作者视角只查询**实际归因到本人**的预约，不会返回某套本人推广过的房源的全部预约。即使具有 `admin`，显式传入视角后也只返回本人在该视角下的记录，并检查对应角色。

详细地址还有字段级限制：原房东或管理员可见；原租客在存在预约款支付记录时可见，即便该款后续已退款或转为其他去向；仅以来源创作者身份读取时不可见，返回 `null`。字段可见性按真实账号身份判断，不单看 `perspective`。

### 输入示例

以下示例由租客账号 `20` 发起：

```http
GET /api/bookings?perspective=tenant&page=1&size=10 HTTP/1.1
Authorization: Bearer <access_token>
Accept: application/json
```

| 参数 | 位置 | 类型 | 必填 | 默认值 | 含义与限制 |
| --- | --- | --- | --- | --- | --- |
| `Authorization` | Header | string | 是 | 无 | 访问令牌，格式为 `Bearer <access_token>` |
| `Accept` | Header | string | 否 | 无 | 示例使用 `application/json` |
| `perspective` | Query | string | 否 | 空字符串 | 支持 `tenant`、`owner`、`creator`；省略或为空时按上述身份规则查询 |
| `page` | Query | integer | 否 | `1` | 页码，范围 `1–10000` |
| `size` | Query | integer | 否 | `10` | 每页数量，范围 `1–50` |

此接口不接收请求体，也没有用户 ID、状态或搜索词查询参数。

### 输出示例

HTTP `200 OK`：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "items": [
      {
        "id": 400,
        "unitId": 101,
        "propertyId": 100,
        "tenantUserId": 20,
        "ownerUserId": 10,
        "title": "示例公寓一居室",
        "address": "示例省示例市示例区示例路1号",
        "startsAt": "2026-11-25T01:00:00Z",
        "status": "ARRIVED",
        "version": 3,
        "source": {
          "touchId": 200,
          "postId": 150,
          "cooperationId": 300,
          "creatorUserId": 30,
          "arrivalFen": 2000,
          "dealFen": 100000,
          "feePerMille": 6,
          "rulesVersion": "2026-11-independent"
        },
        "arrivalReservationId": 900,
        "paymentDeadline": "2026-11-24T02:15:00Z",
        "paymentStatus": "PAID",
        "arrivedAt": "2026-11-25T01:05:00Z",
        "reviewReason": "",
        "createdAt": "2026-11-24T02:00:00Z"
      }
    ],
    "page": 1,
    "size": 10,
    "total": 1
  }
}
```

### 输出外层字段

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `code` | integer | 业务状态码，`0` 表示成功 |
| `message` | string | 结果说明 |
| `data` | object | 预约分页结果 |
| `data.items` | array<object> | 当前页的预约记录 |
| `data.page` | integer | 当前页码 |
| `data.size` | integer | 本次每页数量上限 |
| `data.total` | integer | 当前权限及查询视角范围内的预约总数 |

### 预约记录字段

| 字段 | 类型 | 可为 null | 含义 |
| --- | --- | --- | --- |
| `id` | integer | 否 | 预约 ID |
| `unitId` | integer | 否 | 本次预约的出租单元 ID |
| `propertyId` | integer | 否 | 出租单元所属房源 ID |
| `tenantUserId` | integer | 否 | 原预约租客的用户 ID |
| `ownerUserId` | integer | 否 | 原预约房东的用户 ID |
| `title` | string | 否 | 创建预约时保存的房源标题快照 |
| `address` | string | 是 | 房源详细地址快照；未满足地址可见条件时为 `null` |
| `startsAt` | string<date-time> | 否 | 约定的看房开始时间 |
| `status` | string | 否 | 预约业务状态，取值见下表 |
| `version` | integer | 否 | 预约并发控制版本，后续状态变更操作使用 |
| `source` | object | 是 | 预约保存的推广来源快照；无符合规则的来源时为 `null` |
| `source.touchId` | integer | 否 | 确定本次来源的有效推广触达记录 ID |
| `source.postId` | integer | 否 | 来源推广帖 ID |
| `source.cooperationId` | integer | 否 | 来源推广合作 ID |
| `source.creatorUserId` | integer | 否 | 本次归因的创作者用户 ID |
| `source.arrivalFen` | integer | 否 | 来源快照中的到场奖励总额，单位分 |
| `source.dealFen` | integer | 否 | 来源快照中的成交奖励总额，单位分 |
| `source.feePerMille` | integer | 否 | 来源快照的千分比费率；`6` 表示 `0.6%` |
| `source.rulesVersion` | string | 否 | 来源快照采用的推广规则版本 |
| `arrivalReservationId` | integer | 是 | 到场奖励在推广钱包中的资金预留记录 ID；不是预约 ID，也不是租客预约款支付 ID；没有预留时为 `null` |
| `paymentDeadline` | string<date-time> | 是 | 房东接受后生成的预约款支付截止时间；尚未生成时为 `null`，付款后仍可能保留该时间 |
| `paymentStatus` | string | 否 | 预约款状态，与预约 `status` 独立，取值见下表 |
| `arrivedAt` | string<date-time> | 是 | 系统确认的有效到场时间；尚无到场记录时为 `null` |
| `reviewReason` | string | 否 | 预约解释、争议或人工核查记录的说明；无说明时为空字符串 |
| `createdAt` | string<date-time> | 否 | 预约创建时间 |

`source` 为 `null` 时没有其内部字段；存在时，表中列出的快照字段均有值。

| `status` | 含义 |
| --- | --- |
| `REQUESTED` | 租客已发起，待房东接受 |
| `ACCEPTED` | 房东已接受，待支付预约款 |
| `PAID` | 已支付预约款 |
| `ARRIVED` | 已确认有效到场 |
| `CANCELLED` | 预约已取消 |
| `EXPIRED` | 预约已失效 |
| `REVIEW` | 待人工核查 |
| `NO_SHOW` | 已判定爽约 |

| `paymentStatus` | 含义 |
| --- | --- |
| `NONE` | 没有预约款支付记录 |
| `PAID` | 预约款已支付，尚未作后续处置 |
| `REFUNDED` | 预约款已退还租客 |
| `RENT_CREDIT` | 预约款已用于抵扣租金 |
| `COMPENSATED` | 预约款已按规则用于赔付 |

### 典型失败响应

请求不支持的视角，例如 `perspective=guest`，返回 HTTP `400 Bad Request`：

```json
{
  "code": 40001,
  "message": "业务视角不合法",
  "data": null
}
```

错误字段及通用错误见文末。

## 查询成交意向列表

### 接口与业务含义

**`GET /api/intents`**

查询看房后进入的租赁成交流程，展示双方确认状态、凭证引用、截止时间、推广来源以及关联的线上合同。线上合同流程由签署及首期租金付款推进；接口也能读到旧版线下凭证流程留下的记录。

**涉及角色：** `tenant`、`owner`、`admin`。`creator` 不是此接口支持的独立查询视角。

### 当前鉴权方案

先执行通用认证，再按以下规则筛选：

| 查询方式 | 额外角色要求 | 返回范围 |
| --- | --- | --- |
| `perspective=tenant` | 无额外 `tenant` 角色断言 | `tenantUserId` 等于登录用户 ID 的成交意向 |
| `perspective=owner` | 当前账号具有 `owner` | `ownerUserId` 等于登录用户 ID 的成交意向 |
| 省略或传空，且具有 `admin` | 当前账号具有 `admin` | 全部成交意向 |
| 省略或传空，且不具有 `admin` | 无额外角色断言 | 本人为租客或房东的成交意向并集 |

传入 `perspective=creator` 返回 `400`，不会返回创作者的推荐成交列表。管理员显式传入租客或房东视角时，也只查询本人记录，并遵循对应角色要求。

凭证字段按真实身份裁剪：`ownerEvidence` 仅原房东或管理员可见，`tenantEvidence` 仅原租客或管理员可见。另一方对应数组固定返回 `[]`，所以空数组也可能表示无权查看，不能据此认定对方未上传。

### 输入示例

以下示例由租客账号 `20` 发起：

```http
GET /api/intents?perspective=tenant&page=1&size=10 HTTP/1.1
Authorization: Bearer <access_token>
Accept: application/json
```

| 参数 | 位置 | 类型 | 必填 | 默认值 | 含义与限制 |
| --- | --- | --- | --- | --- | --- |
| `Authorization` | Header | string | 是 | 无 | 访问令牌，格式为 `Bearer <access_token>` |
| `Accept` | Header | string | 否 | 无 | 示例使用 `application/json` |
| `perspective` | Query | string | 否 | 空字符串 | 仅支持 `tenant`、`owner`；省略或为空时按上述身份规则查询 |
| `page` | Query | integer | 否 | `1` | 页码，范围 `1–10000` |
| `size` | Query | integer | 否 | `10` | 每页数量，范围 `1–50` |

此接口不接收请求体，也没有用户 ID、状态或搜索词查询参数。

### 输出示例

HTTP `200 OK`：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "items": [
      {
        "id": 500,
        "bookingId": 400,
        "unitId": 101,
        "tenantUserId": 20,
        "ownerUserId": 10,
        "status": "DRAFT",
        "version": 1,
        "deadline": "2026-11-26T03:00:00Z",
        "ownerConfirmed": true,
        "tenantConfirmed": false,
        "ownerEvidence": [],
        "tenantEvidence": [],
        "source": {
          "touchId": 200,
          "postId": 150,
          "cooperationId": 300,
          "creatorUserId": 30,
          "arrivalFen": 2000,
          "dealFen": 100000,
          "feePerMille": 6,
          "rulesVersion": "2026-11-independent"
        },
        "reviewReason": "",
        "contractId": 700
      }
    ],
    "page": 1,
    "size": 10,
    "total": 1
  }
}
```

### 输出外层字段

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `code` | integer | 业务状态码，`0` 表示成功 |
| `message` | string | 结果说明 |
| `data` | object | 成交意向分页结果 |
| `data.items` | array<object> | 当前页的成交意向记录 |
| `data.page` | integer | 当前页码 |
| `data.size` | integer | 本次每页数量上限 |
| `data.total` | integer | 当前权限及查询视角范围内的成交意向总数 |

### 成交意向记录字段

| 字段 | 类型 | 可为 null | 含义 |
| --- | --- | --- | --- |
| `id` | integer | 否 | 成交意向 ID |
| `bookingId` | integer | 否 | 关联的看房预约 ID |
| `unitId` | integer | 否 | 本次租赁的出租单元 ID |
| `tenantUserId` | integer | 否 | 成交意向中租客的用户 ID |
| `ownerUserId` | integer | 否 | 成交意向中房东的用户 ID |
| `status` | string | 否 | 成交意向状态，取值见下表 |
| `version` | integer | 否 | 成交意向并发控制版本，后续操作使用 |
| `deadline` | string<date-time> | 否 | 成交流程的截止时间；合同邀请沿用此截止时间 |
| `ownerConfirmed` | boolean | 否 | 房东是否已完成本流程中的确认；线上合同流程中发送邀请即会设为 `true` |
| `tenantConfirmed` | boolean | 否 | 租客是否已完成本流程中的确认；线上合同流程中签署合同即会设为 `true` |
| `ownerEvidence` | array<integer> | 否 | 房东提交的私有凭证文件 ID；无上传或当前账号无权查看时为 `[]` |
| `tenantEvidence` | array<integer> | 否 | 租客提交的私有凭证文件 ID；无上传或当前账号无权查看时为 `[]` |
| `source` | object | 是 | 本次成交意向保存的推广来源快照；无来源时为 `null` |
| `source.touchId` | integer | 否 | 来源有效推广触达记录 ID |
| `source.postId` | integer | 否 | 来源推广帖 ID |
| `source.cooperationId` | integer | 否 | 来源推广合作 ID |
| `source.creatorUserId` | integer | 否 | 归因的创作者用户 ID |
| `source.arrivalFen` | integer | 否 | 快照中的到场奖励总额，单位分 |
| `source.dealFen` | integer | 否 | 快照中的成交奖励总额，单位分 |
| `source.feePerMille` | integer | 否 | 千分比费率；`6` 表示 `0.6%` |
| `source.rulesVersion` | string | 否 | 来源快照的规则版本 |
| `reviewReason` | string | 否 | 成交争议、审核等环节记录的说明；无说明时为空字符串 |
| `contractId` | integer | 是 | 关联的线上合同 ID；未建立线上合同时为 `null` |

`source` 为 `null` 时没有其内部字段。凭证数组中的每个元素都是文件 ID，不是文件内容或公开下载链接，读取私有文件仍须通过文件接口鉴权。双方确认不等于成交已生效，应以 `status` 为准。

| `status` | 含义 |
| --- | --- |
| `DRAFT` | 成交意向已建立，仍在签约或确认阶段 |
| `REVIEW` | 待人工审核，主要对应线下凭证流程 |
| `DISPUTED` | 成交意向处于争议中 |
| `ACTIVE` | 成交已确认，租赁已生效 |
| `REJECTED` | 成交审核未通过 |
| `EXPIRED` | 意向已过期 |
| `CANCELLED` | 意向已取消 |
| `ENDED` | 已生效租赁已结束 |

### 典型失败响应

传入 `perspective=creator`，返回 HTTP `400 Bad Request`：

```json
{
  "code": 40001,
  "message": "业务视角不合法",
  "data": null
}
```

错误字段及通用错误见文末。

## 查询奖励列表

### 接口与业务含义

**`GET /api/rewards`**

查询已生成的到场奖励或成交奖励，展示房东支付总额、平台服务费、创作者实得、可结算时间、争议及冲正状态。房东查看支付方记录，创作者查看收益记录，管理员查看全量核对队列。

**涉及角色：** `owner`、`creator`、`admin`。该列表不提供 `tenant` 查询视角。

到场奖励与成交奖励分别产生、独立结算，不相互抵扣。当前奖励结算属于模拟资金流程，列表查询本身不执行付款或结算。

### 当前鉴权方案

先执行通用认证，再按以下规则筛选：

| 查询方式 | 额外角色要求 | 返回范围 |
| --- | --- | --- |
| `perspective=owner` | 当前账号具有 `owner` | `ownerUserId` 等于登录用户 ID 的奖励 |
| `perspective=creator` | 当前账号具有 `creator` | `creatorUserId` 等于登录用户 ID 的奖励 |
| 省略或传空，且具有 `admin` | 当前账号具有 `admin` | 全部奖励 |
| 省略或传空，且不具有 `admin` | 无额外角色断言 | 本人为支付房东或受益创作者的奖励并集 |

`perspective=tenant` 返回 `400`。原租客不会仅因参与预约而出现在此列表的筛选范围内。管理员显式选择房东或创作者视角时，也只查看本人记录并检查对应角色。

### 输入示例

以下示例由创作者账号 `30` 发起：

```http
GET /api/rewards?perspective=creator&page=1&size=10 HTTP/1.1
Authorization: Bearer <access_token>
Accept: application/json
```

| 参数 | 位置 | 类型 | 必填 | 默认值 | 含义与限制 |
| --- | --- | --- | --- | --- | --- |
| `Authorization` | Header | string | 是 | 无 | 访问令牌，格式为 `Bearer <access_token>` |
| `Accept` | Header | string | 否 | 无 | 示例使用 `application/json` |
| `perspective` | Query | string | 否 | 空字符串 | 仅支持 `owner`、`creator`；省略或为空时按上述身份规则查询 |
| `page` | Query | integer | 否 | `1` | 页码，范围 `1–10000` |
| `size` | Query | integer | 否 | `10` | 每页数量，范围 `1–50` |

此接口不接收请求体，也没有用户 ID、奖励类型或状态查询参数。

### 输出示例

HTTP `200 OK`：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "items": [
      {
        "id": 600,
        "bookingId": 400,
        "intentId": null,
        "kind": "ARRIVAL_REWARD",
        "ownerUserId": 10,
        "creatorUserId": 30,
        "grossFen": 2000,
        "feeFen": 12,
        "netFen": 1988,
        "status": "WAITING",
        "eligibleAt": "2026-11-27T01:05:00Z",
        "reason": "",
        "reversed": false
      }
    ],
    "page": 1,
    "size": 10,
    "total": 1
  }
}
```

### 输出外层字段

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `code` | integer | 业务状态码，`0` 表示成功 |
| `message` | string | 结果说明 |
| `data` | object | 奖励分页结果 |
| `data.items` | array<object> | 当前页的奖励记录 |
| `data.page` | integer | 当前页码 |
| `data.size` | integer | 本次每页数量上限 |
| `data.total` | integer | 当前权限及查询视角范围内的奖励总数 |

### 奖励记录字段

| 字段 | 类型 | 可为 null | 含义 |
| --- | --- | --- | --- |
| `id` | integer | 否 | 奖励记录 ID |
| `bookingId` | integer | 否 | 产生奖励的看房预约 ID |
| `intentId` | integer | 是 | 关联的成交意向 ID；到场奖励通常为 `null`，成交奖励关联具体意向 |
| `kind` | string | 否 | 奖励类型：`ARRIVAL_REWARD` 为到场奖励，`DEAL_REWARD` 为成交奖励 |
| `ownerUserId` | integer | 否 | 支付该奖励的原房东用户 ID |
| `creatorUserId` | integer | 否 | 获得该奖励的来源创作者用户 ID |
| `grossFen` | integer | 否 | 奖励总额，单位分，即房东承担的该笔奖励金额 |
| `feeFen` | integer | 否 | 平台服务费，单位分 |
| `netFen` | integer | 否 | 创作者实得，单位分，等于 `grossFen - feeFen` |
| `status` | string | 否 | 奖励处理状态，取值见下表 |
| `eligibleAt` | string<date-time> | 否 | 最早可结算时间，不是实际到账时间；通常为奖励产生或争议重新批准后的 `48` 小时 |
| `reason` | string | 否 | 奖励异议或人工核查记录的原因；无原因时为空字符串 |
| `reversed` | boolean | 否 | 是否存在针对该奖励的冲正记录，由后端查询得出；`true` 表示已作冲正处理 |

| `status` | 含义 |
| --- | --- |
| `WAITING` | 等待满足结算时间及其他条件 |
| `DISPUTED` | 存在异议，冻结自动结算 |
| `SETTLED` | 已完成模拟结算 |
| `REJECTED` | 人工核查未通过，不予结算 |

冲正通过独立记录和资金流水实现，因此已冲正的记录仍可能保持 `status=SETTLED`；展示最终结果时应同时读取 `reversed`。本接口不返回费率字段，当前规则的服务费为总额的 `0.6%`，按分四舍五入。

### 典型失败响应

已登录但不具备 `creator`，仍请求 `perspective=creator`，返回 HTTP `403 Forbidden`：

```json
{
  "code": 40301,
  "message": "无权访问",
  "data": null
}
```

错误字段及通用错误见文末。不支持的视角返回 HTTP `400`、`code=40001`、`message=业务视角不合法`。

## 查询合同列表

### 接口与业务含义

**`GET /api/contracts`**

查询租赁合同及其完整分期账单。返回合同双方、固定条款正文、正文摘要、签署状态、起止日期、付款周期、可用预约款抵扣额和账单付款信息。该列表响应包含正文及全部分期账单，前端无需将其当成只有标题的合同摘要列表。

**涉及角色：** `tenant`、`owner`、`admin`。仅有 `creator` 身份不构成读取合同的授权依据。

### 当前鉴权方案

先执行通用认证，再按以下规则筛选：

| 查询方式 | 额外角色要求 | 返回范围 |
| --- | --- | --- |
| `perspective=tenant` | 无额外 `tenant` 角色断言 | `tenantUserId` 等于登录用户 ID 的合同 |
| `perspective=owner` | 当前账号具有 `owner` | `ownerUserId` 等于登录用户 ID 的合同 |
| 省略或传空，且具有 `admin` | 当前账号具有 `admin` | 全部合同 |
| 省略或传空，且不具有 `admin` | 无额外角色断言 | 本人为租客或房东的合同并集 |

来源创作者不会因获得推广奖励而取得合同正文、签名或租金账单的读取权限。管理员显式传入租客或房东视角时，也只查询本人记录，并遵循对应角色要求。

### 输入示例

以下示例由租客账号 `20` 发起：

```http
GET /api/contracts?perspective=tenant&page=1&size=10 HTTP/1.1
Authorization: Bearer <access_token>
Accept: application/json
```

| 参数 | 位置 | 类型 | 必填 | 默认值 | 含义与限制 |
| --- | --- | --- | --- | --- | --- |
| `Authorization` | Header | string | 是 | 无 | 访问令牌，格式为 `Bearer <access_token>` |
| `Accept` | Header | string | 否 | 无 | 示例使用 `application/json` |
| `perspective` | Query | string | 否 | 空字符串 | 仅支持 `tenant`、`owner`；省略或为空时按上述身份规则查询 |
| `page` | Query | integer | 否 | `1` | 页码，范围 `1–10000` |
| `size` | Query | integer | 否 | `10` | 每页数量，范围 `1–50` |

此接口不接收请求体，也没有用户 ID、合同状态或搜索词查询参数。

### 输出示例

HTTP `200 OK`。示例合同租期两个月、月付，因此返回全部两期账单：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "items": [
      {
        "id": 700,
        "intentId": 500,
        "bookingId": 400,
        "unitId": 101,
        "ownerUserId": 10,
        "tenantUserId": 20,
        "ownerUsername": "owner_demo",
        "tenantUsername": "tenant_demo",
        "monthlyRentFen": 300000,
        "startDate": "2026-12-01",
        "endDate": "2027-02-01",
        "termMonths": 2,
        "paymentCycleMonths": 1,
        "bodyText": "享租客租赁合同（平台模板）\n出租方账号：owner_demo\n承租方账号：tenant_demo\n房源：示例公寓一居室\n地址：示例省示例市示例区示例路1号\n出租单元编号：101\n租赁期间：2026-12-01 至 2027-01-31（含）\n租期：2个月\n月租金：3000.00元\n付款周期：每1个月一期，最后一期按剩余完整月份计费。\n房东发送邀请时确认以上条款；租客查看并点击签署，签名取当前登录用户名。\n请在邀请截止前签署并支付首期租金。未退款的50元预约款抵扣首期租金，已退款则不抵扣。\n后续各期账单按合同自动生成，由租客主动支付，不自动扣款。当前租金付款为模拟支付。\n已发送合同的内容固定保存。取消、争议及提前解约按平台流程处理，付款记录保留。",
        "bodySha256": "c1a34d45e040459d94ab3cae085f2f0565b08d7de234fd8860f0eec8023e6da8",
        "status": "PENDING_SIGNATURE",
        "version": 0,
        "deadline": "2026-11-26T03:00:00Z",
        "ownerSignedAt": "2026-11-25T03:00:00Z",
        "tenantSignedAt": null,
        "tenantSignature": null,
        "availableCreditFen": 5000,
        "bills": [
          {
            "id": 800,
            "periodNo": 1,
            "periodStart": "2026-12-01",
            "periodEnd": "2027-01-01",
            "dueAt": "2026-11-26T03:00:00Z",
            "amountFen": 300000,
            "status": "PENDING",
            "paidAt": null,
            "creditFen": 0,
            "paidFen": 0,
            "paymentId": null
          },
          {
            "id": 801,
            "periodNo": 2,
            "periodStart": "2027-01-01",
            "periodEnd": "2027-02-01",
            "dueAt": "2026-12-31T16:00:00Z",
            "amountFen": 300000,
            "status": "PENDING",
            "paidAt": null,
            "creditFen": 0,
            "paidFen": 0,
            "paymentId": null
          }
        ]
      }
    ],
    "page": 1,
    "size": 10,
    "total": 1
  }
}
```

### 输出外层字段

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `code` | integer | 业务状态码，`0` 表示成功 |
| `message` | string | 结果说明 |
| `data` | object | 合同分页结果 |
| `data.items` | array<object> | 当前页的合同，包含正文与账单 |
| `data.page` | integer | 当前页码 |
| `data.size` | integer | 本次每页数量上限 |
| `data.total` | integer | 当前权限及查询视角范围内的合同总数，不是账单数 |

### 合同记录字段

| 字段 | 类型 | 可为 null | 含义 |
| --- | --- | --- | --- |
| `id` | integer | 否 | 合同 ID |
| `intentId` | integer | 否 | 关联的成交意向 ID |
| `bookingId` | integer | 否 | 关联的看房预约 ID |
| `unitId` | integer | 否 | 合同约定的出租单元 ID |
| `ownerUserId` | integer | 否 | 合同房东的用户 ID |
| `tenantUserId` | integer | 否 | 合同租客的用户 ID |
| `ownerUsername` | string | 否 | 发出合同时固定保存的房东账号名 |
| `tenantUsername` | string | 否 | 发出合同时固定保存的租客账号名 |
| `monthlyRentFen` | integer | 否 | 月租金，单位分；示例为每月 `3000.00` 元 |
| `startDate` | string<date> | 否 | 起租日，包含当天 |
| `endDate` | string<date> | 否 | 租期结束边界，**不包含当天**；示例最后租赁日为 `2027-01-31` |
| `termMonths` | integer | 否 | 完整日历月租期；创建时支持 `1–36` 个月 |
| `paymentCycleMonths` | integer | 否 | 每期付款覆盖月数；当前支持 `1`、`3`、`6`、`12`，最后一期可少于该月数 |
| `bodyText` | string | 否 | 服务端生成并固定保存的完整合同正文；JSON 中的 `\n` 是换行符 |
| `bodySha256` | string | 否 | `bodyText` 的 UTF-8 内容 SHA-256 摘要，64 位小写十六进制；签署接口用其检查当前确认的正文 |
| `status` | string | 否 | 合同状态，取值见下表 |
| `version` | integer | 否 | 合同并发控制版本，后续签署、取消等操作使用 |
| `deadline` | string<date-time> | 否 | 邀请阶段签署并支付首期租金的截止时间；不是整份租约的结束日期 |
| `ownerSignedAt` | string<date-time> | 否 | 房东发出邀请并确认条款的服务端时间 |
| `tenantSignedAt` | string<date-time> | 是 | 租客签署时间；尚未签署时为 `null` |
| `tenantSignature` | string | 是 | 签署时读取的租客当前登录账号名；尚未签署时为 `null`，不是手写签名图片 |
| `availableCreditFen` | integer | 否 | 当前关联预约款为 `PAID` 时返回 `5000`，否则为 `0`；用于提示首期可能抵扣的预约款，不表示已经抵扣，最终付款时重新检查 |
| `bills` | array<object> | 否 | 合同全部分期账单，按 `periodNo` 升序排列，不单独分页；每期字段见下表 |

### 分期账单字段

下列路径相对于每个合同中的 `bills[]`：

| 字段 | 类型 | 可为 null | 含义 |
| --- | --- | --- | --- |
| `id` | integer | 否 | 租金账单 ID |
| `periodNo` | integer | 否 | 账单期数，从 `1` 开始 |
| `periodStart` | string<date> | 否 | 本期覆盖的租赁起始日，包含当天 |
| `periodEnd` | string<date> | 否 | 本期覆盖的租赁结束边界，**不包含当天** |
| `dueAt` | string<date-time> | 否 | 本期付款截止时间；首期使用合同邀请截止时间，后续各期使用该期起始日北京时间零点 |
| `amountFen` | integer | 否 | 本期应付租金总额，单位分，未扣除预约款抵扣 |
| `status` | string | 否 | 账单状态：`PENDING` 待付款，`PAID` 已付款，`CANCELLED` 已取消 |
| `paidAt` | string<date-time> | 是 | 本期实际完成模拟付款的时间；未付款时为 `null` |
| `creditFen` | integer | 否 | 该期实际使用的预约款抵扣额，单位分；无付款记录时为 `0`，预约款仅用于首期 |
| `couponId` | integer | 是 | 本期付款实际核销的租客券 ID。未核销时为 `null` |
| `couponDiscountFen` | integer | 否 | 本期付款实际使用的优惠券金额。历史无券付款为 `0` |
| `paidFen` | integer | 否 | 扣除预约款和优惠券后的实际支付金额，单位分。无付款记录时为 `0` |
| `paymentId` | integer | 是 | 关联的租金付款记录 ID；尚无付款记录时为 `null` |

已付款记录满足 `amountFen = creditFen + couponDiscountFen + paidFen`。原额 300000 分的首期账单抵扣 5000 分预约款后，无券实付 295000 分，另用 20000 分券则实付 275000 分。未付款时这三个实付、抵扣字段均为零。可用券查询与付款请求字段见[房东优惠券](owner-coupons.md)。

| 合同 `status` | 含义 |
| --- | --- |
| `PENDING_SIGNATURE` | 房东已确认条款，待租客签署 |
| `SIGNED` | 租客已签署，待支付首期租金 |
| `ACTIVE` | 已完成签署和首期付款，合同生效 |
| `CANCELLED` | 合同已取消 |
| `EXPIRED` | 邀请流程超时失效 |
| `DISPUTED` | 合同关联流程存在争议 |
| `ENDED` | 已生效合同结束 |

### 典型失败响应

传入 `perspective=creator`，返回 HTTP `400 Bad Request`：

```json
{
  "code": 40001,
  "message": "合同视角不合法",
  "data": null
}
```

错误字段及通用错误见下节。

## 通用失败响应与字段说明

五个接口的失败响应均使用以下结构，实际 HTTP 状态和提示依失败原因变化：

```json
{
  "code": 40101,
  "message": "请先登录",
  "data": null
}
```

| 字段 | 类型 | 含义 |
| --- | --- | --- |
| `code` | integer | 非零业务错误码，应结合 HTTP 状态处理 |
| `message` | string | 失败原因提示；认证链中不同失败原因可能产生不同提示 |
| `data` | null | 失败时不返回分页及业务数据 |

| HTTP 状态 | `code` | 场景及当前提示 |
| --- | --- | --- |
| `400` | `40001` | `page`、`size` 超出允许范围：`分页参数不合法` |
| `400` | `40001` | 查询参数无法转换为要求的类型，例如 `page=abc`：`请求参数不合法` |
| `400` | `40001` | `perspective` 不受支持：合作为 `合作视角不合法`，预约、意向、奖励为 `业务视角不合法`，合同为 `合同视角不合法` |
| `401` | `40101` | 未登录、令牌无效或过期、会话撤销、账号不可用；例如 `请先登录` 或 `登录凭证无效或已过期` |
| `403` | `40301` | 显式选择房东或创作者视角，但缺少相应角色：`无权访问` |
| `503` | `50301` | 数据库或 Redis 暂不可用：`服务暂不可用，请稍后重试` |

仅因当前用户没有匹配记录，不会返回 `403` 或 `404`，而是成功返回空列表。角色不足且触发了显式角色检查时，才按该检查返回 `403`。

## 核对依据

请求签名及默认值核对自 `PromotionController`、`BookingController`、`ContractController`；字段核对自 `PromotionContracts`、`BookingContracts`、`ContractContracts`；权限、字段裁剪和计算规则核对自相应业务服务、`SecurityConfig`、`JwtUserConverter`、`BusinessActor`、`PageResult` 和 `GlobalExceptionHandler`。

本文是文档示例，响应使用虚构数据，未启动后端或请求真实业务接口。
