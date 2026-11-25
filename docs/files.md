# 文件上传与授权读取

模块日期：2026-11-13。用于房东身份材料、产权材料、成交凭证图片以及公开图片。

## 已实现接口

| 方法 | 路径 | 请求 | 权限与结果 |
| --- | --- | --- | --- |
| POST | /api/files | multipart/form-data：file文件、purpose字符串 | 必须登录，成功201；上传者由JWT确定 |
| GET | /api/files/{id} | 无请求体 | 上传者或管理员，成功200返回元数据 |
| GET | /api/files/{id}/content | 无请求体 | PUBLIC可匿名；PRIVATE仅上传者或管理员 |
| HEAD | /api/files/{id}/content | 无请求体 | 与内容读取相同权限，仅返回响应头 |

元数据接口不会返回内部磁盘目录、storageKey或私有材料内容。未就绪、失败、删除、不存在或无读取权限的内容统一返回404。

## 上传规则

- 本阶段只支持真实JPEG、PNG图片，不支持PDF、SVG、压缩包或其他类型；每次请求上传一个文件。
- 上传者与角色来自已认证JWT。客户端不能通过额外提交uploaderUserId或visibility改变文件归属及访问分类。
- 单文件原始输入与重编码结果均不得超过5 MiB，multipart总请求限制6 MiB。
- 图片长、宽分别最多6000像素，总像素最多1200万；先检查头部尺寸再完整解码，每实例最多同时解码两张图片。
- 依据实际内容解码，不信任客户端Content-Type；文件扩展名必须与实际格式相符。
- 重新绘制并编码成规范JPEG/PNG，清除原始元信息和尾部附加数据，SHA-256基于最终存储字节。这不是原始凭证的取证归档或杀毒服务。
- 原始文件名仅用于展示，剥离路径前缀并拒绝控制字符、冒号等；存储键使用服务端生成的随机UUID。

用途与分类固定对应：

| purpose | visibility | 用途 |
| --- | --- | --- |
| OWNER_IDENTITY | PRIVATE | 房东身份图片材料 |
| PROPERTY_OWNERSHIP | PRIVATE | 产权图片材料 |
| LEASE_EVIDENCE | PRIVATE | 成交图片凭证 |
| PUBLIC_IMAGE | PUBLIC | 允许公开访问的图片内容 |

提交PUBLIC_IMAGE就表示允许他人直接访问该图片内容；未来业务不能将身份证明当作PUBLIC_IMAGE上传。元数据列表尚未实现，单个元数据仍仅向上传者和管理员开放。

## 响应示例

上传成功HTTP 201：

```json
{
  "code": 0,
  "message": "成功",
  "data": {
    "id": 1,
    "originalFilename": "proof.png",
    "mediaType": "image/png",
    "sizeBytes": 1024,
    "purpose": "OWNER_IDENTITY",
    "visibility": "PRIVATE",
    "status": "READY",
    "contentUrl": "/api/files/1/content"
  }
}
```

文件元数据使用ApiResponse，文件内容接口成功时返回图片二进制。私有材料使用attachment下载，公开图片使用inline。文件内容响应设置nosniff及限制内容执行的响应头。

## Apifox 验证约定

本模块不会自行启动后端；启动和真实HTTP联调仍需用户明确批准。

- 登录后取得Access Token。
- 新建POST `/api/files`，添加`Authorization: Bearer <accessToken>`。
- Body选择form-data，添加`file`（File类型，选择虚构PNG/JPEG）和`purpose`（Text类型，填OWNER_IDENTITY）。让Apifox自动生成含boundary的Content-Type，不手动写死该请求头。
- 成功后取得文件ID，请求GET `/api/files/{id}`及GET `/api/files/{id}/content`，携带同一用户的Access Token。
- 用另一个普通账号读取私有文件应返回404；匿名上传和查询元数据返回401，匿名读取私有内容返回404。
- PUBLIC_IMAGE的内容可以匿名读取，元数据不向其他普通账号开放。
- 上传文本伪装图片应415，扩展名不匹配或尺寸过大应400，字节大小超限应413。

前端读取私有内容要使用带Authorization的fetch等请求，再按需要转换为Blob；不能把JWT放进URL，也不能仅将私有地址直接放入不携带请求头的img标签。

## 存储与一致性

- 本地默认根目录`.local/uploads`，从项目根或backend目录运行时均解析到项目根。公私内容分别存入public与private子目录，整个目录不注册成静态资源目录。
- 生产启用prod时要求FILE_STORAGE_ROOT环境变量，使用应用专属、可信且可持久化的目录。文件系统目录权限由部署方限制，其他进程不能任意修改其中内容。
- LocalFileStorage拒绝路径穿越、非法存储键、符号链接和覆盖已有对象；通过FileStorage接口为后续对象存储适配留出边界。
- 上传先校验并重编码，再以REQUIRES_NEW短事务创建PENDING记录；写入完成后以短事务条件更新为READY。
- 写入或状态提交失败会尝试设为FAILED并清理本次写入的文件；若数据库提交结果无法确认，则保留字节内容并记录日志，避免删除实际上已提交为READY的文件。
- 进程强制退出或数据库长期不可用仍可能留下PENDING/FAILED记录和孤立文件。自动巡检、过期清理、上传容量配额及文件删除接口不在本模块范围内，需后续补齐；此处不宣称数据库与磁盘具备分布式原子事务。
- SQL脚本为infra/sql/create_file_object_table.sql。此次通过独立JDBC工具核实已有表的12列和约束，未重建已有表。

## 错误状态

| HTTP | code | 场景 |
| --- | --- | --- |
| 400 | 40001 | 缺少文件、用途或非法参数，图片尺寸不合法 |
| 401 | 40101 | 上传或查询元数据时未登录，或Bearer凭证无效 |
| 404 | 40401 | 文件不存在、未就绪或当前身份不可读取 |
| 413 | 41301 | 文件或multipart请求超过大小上限 |
| 415 | 41501 | 请求类型、文件真实格式不支持或图片损坏 |
| 429 | 42901 | 当前实例图片解码并发已满 |
| 503 | 50301 | 文件存储、数据库或相关服务不可用 |

## 验证边界

2026-11-13实际执行下述6个测试类并成功打包：共42项，41项通过、1项因Windows符号链接权限跳过；无失败。通过独立JDBC工具确认已有文件表12列及必要约束，没有重建或清空表。源码注释检查覆盖56个Java文件，缺失类/方法说明为0。

本模块测试采用真实图片解码、临时文件系统、MockMvc安全过滤链和真实MySQL数据访问；不启动实际HTTP后端。FilePersistenceIT只加载数据库、MyBatis及事务组件，使用随机测试账号，结束后精确清理自身数据。

执行测试时显式列出测试类，避免运行需要启动批准的AuthLiveIT：

```powershell
mvn -f backend/pom.xml "-Dtest=AuthWebTest,JwtConfigTest,ImageUploadValidatorTest,LocalFileStorageTest,FileServiceTest,FilePersistenceIT" test
```

Windows符号链接测试在系统未授予创建符号链接权限时会跳过，不能记为该平台已经完成真实链接攻击验收。真实multipart HTTP边界、反向代理、完整生产部署和病毒扫描仍未验收。

安全设计参考：[OWASP文件上传建议](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html)。
