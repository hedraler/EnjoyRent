# 第一版验收记录

本记录包含 2026-11-15 的第一版验收及后续复验。

2026-12-16 起，Windows 本地开发环境与独立复查结果见[完整测试验收报告](完整测试验收报告.md)。历史记录中的服务状态、端口、已安装结构和命令只适用于对应日期，当前请使用[项目入口](../README.md)中的脚本。

## 预约款资金流向升级（2026-11-20）

- 新库DDL及记账服务已切换到每次动账一条资金流向记录；Java/MySQL枚举、来源去向校验、父子类型一致约束、唯一记录、事务回滚及不可改删保护均已验证。
- `WorkflowPersistenceIT`28项、`DepositEntryMigrationIT`6项全部通过。迁移覆盖空旧库、四种动账、原记录归档、异常分录／科目／枚举拒绝、停写确认、切换后写入及归档保护，均在随机独立MySQL库执行并清理。
- `WorkflowWebTest`6项及`WalletWebTest`7项MockMvc回归通过；本次47个不同用例全部通过，JDK21可执行JAR打包成功。运行日志位于`backend/target/deposit-tests.log`、`deposit-migration-final.log`和`deposit-web-package.log`。
- 本次未启动真实HTTP服务器，未对既有业务库应用新迁移。下方2026-11-15安装记录仍对应旧版预约款结构；实际升级步骤见[运行说明](runbook.md#预约款资金流向迁移)。

## 已有阶段

认证、文件、房东、房源和资金验收见auth-jwt.md、files.md、owner-catalog.md、wallet.md。各阶段的临时 HTTP 服务器均已关闭。

## 本轮非HTTP验证

- 真实MySQL工作流25项通过：来源及快照、过期/自我推广、并发预算、重复付款/超时、跨房间去重、独立奖励、意向到期、异议冻结、退款/抵租竞争、私有凭证、咨询通知隐私、收藏审计、独立冲正及分间出租；另覆盖真实结构变更保护、到场滚动30天边界、爽约独立证据、历史权益保留、预约款不可变及纳秒输入规范化幂等。
- 工作流MockMvc6项通过：公开私有边界、管理员权限、身份不可冒充、非法输入、付款金额由服务器指定、来源必须登录。
- 明确选择14个非HTTP类，累计112个不同用例，111通过、1因Windows符号链接权限跳过，失败及错误0；最新全类回归与最后精度修正复验分别见.local/final-all-non-http.log、.local/workflow-final-package.log，JAR已重新打包。未含LiveIT。文件、房源、钱包、工作流数据库回归现在全部使用严格隔离的随机库并结束销毁，不需要等待业务库DDL；OwnerCatalogPersistenceIT已回归通过。
- 前端单元13项通过，最终21项API模拟浏览器回归全部通过，vue-tsc和生产构建通过；日志.local/final-browser-tests.log。最新桌面/手机截图已检查，导航支持窄屏横向滚动。模拟API不等于真实联调。
- JavaDoc核查123个Java源码，类型和显式方法缺失0；差异检查通过，文件数以末次检查为准。

## 业务库安装（2026-11-15）

2026-11-15用户明确批准：“批准将这4份SQL增量安装到本机 enjoy_rent 数据库，不启动后端。”此前自动审批的授权要求已满足，已执行.local/ApplyBusinessSchema.java，安装4份增量：20张新表、6个保护触发器、钱包结算约束及零余额平台账户。钱包原有3张受影响表结构已备份至.local/wallet-schema-before-rewards.sql。安装日志.local/business-schema-install.log。

独立只读核验.local/VerifyBusinessSchema.java通过：20表、162列的名称/类型/空值/长度或时间精度、108项新表主键/唯一键/外键/CHECK均与SQL核对；6个新增保护触发器的事件、目标表及SIGNAL动作匹配，原钱包4个保护触发器保留；钱包4项扩展CHECK为ENFORCED。平台可用/冻结均0，20张新业务表行数合计0，未写入演示充值或测试数据，未改写历史流水。核验日志.local/business-schema-verify.log。安装已完成，不应重复执行创建或扩展脚本。

## 单实例真实 HTTP 与 RocketMQ 验收（2026-11-29）

`WorkflowLiveIT` 已通过。单个临时后端跑通推广、预约付款、到场、退款、意向审核与独立奖励。房东接受预约后，原租客能从未读业务收件箱打开对应来信，其他租客访问同一详情得到 404。关闭数据库到期补查后，真实 Broker 使未付款预约到期，已付款预约维持原状态。验收使用随机独立库和两个隔离 Topic。[一期验收记录](rocketmq-phase1-verification.md)

## 交付

功能见booking.md，运行和SQL顺序见runbook.md。产物backend/target/enjoy-rent-backend-1.0-SNAPSHOT.jar、frontend-user/dist。不主动Git提交推送，未重新忽略frontend。

Nginx/systemd仅示例，未公网发布或完成压力、生产恢复演练。真实支付、提现及官方核验不在本版范围。
