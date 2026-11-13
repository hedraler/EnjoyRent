# 第1天：从空目录到可验证的工程骨架

## 最新进展（2026-11-12）

用户已取消10天/80小时限制；下方原日计划与状态表保留为历史，不表示当前进度。

- 账号表脚本、注册事务、统一响应、异常处理、JWT登录/刷新/退出/当前用户已实现。
- 认证使用JWT、Redis登录撤销与刷新状态。2026-11-12改为JSON双Token，刷新和退出JSON提交refreshToken；不使用认证Cookie、CSRF接口或Spring Session。前端接入时按约定保存到localStorage。
- 15项默认测试与5项真实HTTP/MySQL/Redis集成测试实际通过，共20项；可执行JAR打包成功。当前接口、调用方法与验收边界见[JWT认证接口](auth-jwt.md)。
- 原RocketMQ同一key发送/目标/消费日志仍需单独保存，不能用本轮认证测试替代MQ验收。

状态：学员已创建Maven工程、加入RocketMQ客户端依赖；2026-11-07截图确认Docker NameServer容器Up且日志boot success。Broker注册已由2026-11-07截图确认；2026-11-08 Topic路由与DELAY属性已验收，真实延时收发待完成。日期是记录日期，不代表必须在该自然日完成全部步骤。

## 今天的交付

Java工程可启动；真实RocketMQ延时消息发送并消费；MySQL和Redis可连接；注册登录、会话与角色权限在Apifox验收；建立必要核心表和前端布局。

## 步骤与验收

| 顺序 | 学员任务 | 验收依据 | 状态 |
| --- | --- | --- | --- |
| 0 | 创建后端Maven工程、选择JDK21，初始化Git | backend/pom.xml；Maven与Java版本；初次Git提交 | 未完成 |
| 1 | 学习并运行真实RocketMQ延时收发 | 真实Broker；唯一key/消息ID；发送、到期及消费时间 | 进行中：NameServer、Broker注册已验收；Topic已验收，延时收发待完成 |
| 2 | 启动最小Spring Boot应用、确定健康接口契约并实现 | Apifox GET /api/health 返回200及约定JSON | 未完成 |
| 3 | 配置独立MySQL库和Redis连接、执行编号SQL | 实际连接和建表结果；不使用参考版业务数据 | 未完成 |
| 4 | 在Apifox确定注册/登录/退出/当前用户契约 | 输入约束、Cookie/CSRF方案、成功和失败用例已明确 | 未完成 |
| 5 | 分别实现注册、登录、会话、退出与角色权限 | Apifox正常路径和400/401/403/409等适用场景 | 未完成 |
| 6 | 核对核心表约束，创建前端布局骨架 | 可解释表关系、可启动页面；当天Git提交与记录 | 未完成 |

第1天先验证MQ技术风险，再开发登录；预约关闭、预算释放、重复消费和补查恢复属于第5天，不在第1天伪装完成。

## 当前步骤0：只创建空Maven工程

使用IntelliJ IDEA的普通Java/Maven项目入口创建后端，不选择多模块或微服务模板；不必依赖Spring Initializr是否提供某个旧补丁版本。

- 路径：项目根目录下的backend。
- JDK：21。已有便携JDK位置为 ../../Codex全程完成版本/.local/jdk21/jdk-21.0.9+10（从backend出发）。
- groupId：com.enjoyrent。
- artifactId：enjoy-rent-backend。
- version：0.0.1-SNAPSHOT。
- 若生成了示例Main或测试，只作为模板文件，下一步会解释如何整理。

创建后检查pom.xml中的Java编译目标为21，在IDEA中将Project SDK与Maven Runner JRE都选为21。当前不添加数据库、Security和MQ依赖，下一步逐项理解并加入。

在项目根目录终端初始化版本库（先确认终端所在目录是enjoy-rent）：

```powershell
git init -b main
git status
```

检查待提交文件，不提交.idea、target、密码或工具缓存。工程经检查后再完成首次提交，随后按步骤使用feat/day1-foundation等工作分支。

创建Apifox项目“享租客 EnjoyRent”，新增“本地开发”环境，前置URL为http://127.0.0.1:8088。
目前没有可调用API，先不导入参考版本的7个接口当作学习版成果。到步骤2再设计并测试第一个API。

## 实测记录

- 实际工时：待记录。
- 已创建的API：无。
- MQ实测：NameServer容器Up及boot success已由2026-11-07用户截图确认；Broker注册已由clusterList截图确认；2026-11-08 Topic路由及DELAY属性已验收，Java延时收发待完成。
- 数据库/Redis：未验证。
- Apifox结果：未验证。
- 下一步：学员创建并运行Java测试消费者，再编写生产者发送10秒延时消息。
