# 享租客后端 ER 图

依据仓库 `infra/sql` 的建表脚本及 `extend_wallet_for_rewards.sql` 整理，包含 **46 张表、348 个字段、94 条数据库外键**。这是源码定义的结构，未连接运行中的数据库。

![核心 ER 图](diagrams/backend-er-overview.png)

[矢量总览](diagrams/backend-er-overview.svg) · [完整 Mermaid 源文件](diagrams/backend-er.mmd)

## 图例与口径

- `PK` 为主键，`FK` 为数据库外键，`UK` 为单字段唯一键；联合唯一键另列。
- `||` 表示恰好一个，`o|`（左侧写作 `|o`）表示零或一个，`o{` 表示零到多个。
- Mermaid 实线表示外键参与子表主键的标识关系，虚线表示非标识关系；两者均为真实数据库外键。
- 子表外键可空时，父表端标记为零或一个。基数按 DDL 中主键、唯一键和可空性确定，不把服务层规则当成数据库唯一约束。
- 分图完整展示本模块表的字段，跨模块父表只展示主键；每条外键归入其子表所在分图。
- 金额以整数分存储；`wallet_reservation.settlement_key` 已包含奖励结算扩展。

## 实体目录

| 模块 | 数据表 | 中文含义 |
| --- | --- | --- |
| 用户、身份与文件 | `app_user` | 用户账号 |
| 用户、身份与文件 | `user_role` | 用户角色 |
| 用户、身份与文件 | `user_profile` | 用户资料 |
| 用户、身份与文件 | `creator_profile` | 创作者资料 |
| 用户、身份与文件 | `verified_owner` | 认证房东身份 |
| 用户、身份与文件 | `owner_profile` | 房东账号档案 |
| 用户、身份与文件 | `owner_application` | 房东认证申请 |
| 用户、身份与文件 | `file_object` | 文件元数据 |
| 用户、身份与文件 | `review_event` | 审核记录 |
| 房源与出租单元 | `rental_property` | 房源 |
| 房源与出租单元 | `rental_unit` | 出租单元 |
| 房源与出租单元 | `property_revision` | 房源版本快照 |
| 推广与社区 | `cooperation` | 推广合作 |
| 推广与社区 | `community_post` | 社区帖子 |
| 推广与社区 | `promotion_touch` | 推广触点 |
| 推广与社区 | `post_region` | 帖子地区 |
| 推广与社区 | `user_post_view` | 帖子浏览 |
| 推广与社区 | `user_property_view` | 房源浏览 |
| 推广与社区 | `property_post_comment` | 房源评论 |
| 推广与社区 | `property_comment_reply` | 评论回复关系 |
| 推广与社区 | `property_post_like` | 房源点赞 |
| 推广与社区 | `property_post_favorite` | 房源收藏 |
| 预约与预约款 | `booking` | 看房预约 |
| 预约与预约款 | `booking_payment` | 预约付款 |
| 预约与预约款 | `deposit_transaction` | 预约款流水 |
| 预约与预约款 | `deposit_entry` | 预约款资金流向 |
| 预约与预约款 | `attendance_window` | 到场计奖窗口 |
| 预约与预约款 | `booking_outbox` | 预约延时消息发件箱 |
| 租赁意向与奖励 | `lease_intent` | 租赁意向 |
| 租赁意向与奖励 | `reward_claim` | 推广奖励 |
| 租赁意向与奖励 | `reward_reversal` | 奖励冲正 |
| 租赁意向与奖励 | `lease_contract` | 租赁合同 |
| 租赁意向与奖励 | `rent_bill` | 租金账单 |
| 租赁意向与奖励 | `rent_payment` | 租金付款 |
| 推广钱包 | `wallet_account` | 推广钱包账户 |
| 推广钱包 | `wallet_transaction` | 钱包流水 |
| 推广钱包 | `wallet_entry` | 钱包分录 |
| 推广钱包 | `wallet_reservation` | 奖励资金预留 |
| 通知、咨询与运营 | `operation_event` | 业务操作事件 |
| 通知、咨询与运营 | `notification` | 通知 |
| 通知、咨询与运营 | `conversation` | 咨询会话 |
| 通知、咨询与运营 | `consultation_message` | 咨询留言 |
| 通知、咨询与运营 | `post_favorite` | 帖子收藏 |
| 通知、咨询与运营 | `support_case` | 运营申诉 |
| 通知、咨询与运营 | `user_follow` | 用户关注 |
| 通知、咨询与运营 | `social_notification` | 互动通知 |

## 1. 用户、身份与文件

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
        varchar(32) username UK "必填"
        varchar(100) password_hash "必填"
        boolean enabled "必填"
        timestamp(3) created_at "必填"
        timestamp(3) updated_at "必填"
    }
    %% 创作者资料
    creator_profile {
        bigint user_id PK,FK "必填"
        varchar(40) display_name "必填"
        varchar(500) bio "必填"
        varchar(24) rules_version "必填"
        timestamp(3) created_at "必填"
    }
    %% 文件元数据
    file_object {
        bigint id PK "必填"
        bigint uploader_user_id FK "必填"
        varchar(255) storage_key UK "必填"
        varchar(255) original_filename "必填"
        varchar(100) media_type "必填"
        bigint size_bytes "必填"
        char(64) sha256 "可空"
        varchar(16) visibility "必填"
        varchar(32) purpose "必填"
        varchar(16) status "必填"
        timestamp(3) created_at "必填"
        timestamp(3) updated_at "必填"
    }
    %% 房东认证申请
    owner_application {
        bigint id PK "必填"
        bigint applicant_user_id FK "必填"
        varchar(80) legal_name "必填"
        json identity_file_ids_json "必填"
        varchar(16) status "必填"
        varchar(500) review_reason "可空"
        bigint reviewer_user_id FK "可空"
        bigint verified_owner_id FK "可空"
        timestamp(3) created_at "必填"
        timestamp(3) reviewed_at "可空"
        bigint pending_user_id UK "可空 / 生成列"
    }
    %% 房东账号档案
    owner_profile {
        bigint user_id PK,FK "必填"
        bigint verified_owner_id FK "必填"
        timestamp(3) created_at "必填"
    }
    %% 审核记录
    review_event {
        bigint id PK "必填"
        varchar(16) subject_type "必填"
        bigint subject_id "必填"
        int revision_number "必填"
        bigint reviewer_user_id FK "必填"
        varchar(16) decision "必填"
        varchar(500) reason "必填"
        timestamp(3) created_at "必填"
    }
    %% 用户资料
    user_profile {
        bigint user_id PK,FK "必填"
        varchar(40) display_name "必填"
        varchar(500) bio "必填"
        timestamp(3) updated_at "必填"
    }
    %% 用户角色
    user_role {
        bigint user_id PK,FK "必填"
        varchar(20) role PK "必填"
        timestamp(3) created_at "必填"
    }
    %% 认证房东身份
    verified_owner {
        bigint id PK "必填"
        char(64) identity_hash UK "必填"
        varchar(80) legal_name "必填"
        timestamp(3) created_at "必填"
    }
    app_user ||--o{ user_role : "user_id"
    app_user ||--o| user_profile : "user_id"
    app_user ||--o| creator_profile : "user_id"
    app_user ||--o| owner_profile : "user_id"
    verified_owner ||..o{ owner_profile : "verified_owner_id"
    app_user ||..o{ owner_application : "applicant_user_id"
    app_user |o..o{ owner_application : "reviewer_user_id"
    verified_owner |o..o{ owner_application : "verified_owner_id"
    app_user ||..o{ file_object : "uploader_user_id"
    app_user ||..o{ review_event : "reviewer_user_id"
```

联合唯一约束：

- `review_event(subject_type, subject_id, revision_number)`

## 2. 房源与出租单元

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
    }
    %% 房源版本快照
    property_revision {
        bigint id PK "必填"
        bigint property_id FK "必填"
        int revision_number "必填"
        json snapshot_json "必填"
        timestamp(3) created_at "必填"
    }
    %% 房源
    rental_property {
        bigint id PK "必填"
        bigint owner_user_id FK "必填"
        bigint verified_owner_id FK "必填"
        varchar(16) rental_mode "必填"
        char(64) address_key "必填"
        varchar(16) status "必填"
        boolean published "必填"
        bigint version "必填"
        int revision_number "必填"
        timestamp(3) created_at "必填"
        timestamp(3) updated_at "必填"
    }
    %% 出租单元
    rental_unit {
        bigint id PK "必填"
        bigint property_id FK "必填"
        varchar(24) unit_code "必填"
    }
    %% 认证房东身份
    verified_owner {
        bigint id PK "必填"
    }
    app_user ||..o{ rental_property : "owner_user_id"
    verified_owner ||..o{ rental_property : "verified_owner_id"
    rental_property ||..o{ rental_unit : "property_id"
    rental_property ||..o{ property_revision : "property_id"
```

联合唯一约束：

- `rental_property(verified_owner_id, address_key)`
- `rental_unit(property_id, unit_code)`
- `property_revision(property_id, revision_number)`

## 3. 推广与社区

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
    }
    %% 社区帖子
    community_post {
        bigint id PK "必填"
        bigint author_user_id FK "必填"
        varchar(100) title "必填"
        text body "必填"
        json photo_ids_json "必填"
        bigint cooperation_id FK "可空"
        varchar(16) status "必填"
        bigint version "必填"
        timestamp(3) created_at "必填"
    }
    %% 推广合作
    cooperation {
        bigint id PK "必填"
        bigint unit_id FK "必填"
        bigint owner_user_id FK "必填"
        bigint creator_user_id FK "必填"
        bigint arrival_fen "必填"
        bigint deal_fen "必填"
        int fee_per_mille "必填"
        varchar(24) rules_version "必填"
        timestamp(3) expires_at "必填"
        varchar(16) status "必填"
        bigint version "必填"
        char(36) request_id "必填"
        varchar(500) reason "必填"
        timestamp(3) accepted_at "可空"
        timestamp(3) created_at "必填"
        bigint active_creator "可空 / 生成列"
    }
    %% 帖子地区
    post_region {
        bigint post_id PK,FK "必填"
        varchar(50) province "必填"
        varchar(50) city "必填"
        varchar(50) district "必填"
    }
    %% 推广触点
    promotion_touch {
        bigint id PK "必填"
        bigint tenant_user_id FK "必填"
        bigint post_id FK "必填"
        bigint cooperation_id FK "必填"
        bigint unit_id FK "必填"
        timestamp(3) created_at "必填"
    }
    %% 评论回复关系
    property_comment_reply {
        bigint comment_id PK,FK "必填"
        bigint reply_to_comment_id FK "必填"
    }
    %% 房源评论
    property_post_comment {
        bigint id PK "必填"
        bigint property_id FK "必填"
        bigint author_user_id FK "必填"
        varchar(1000) body "必填"
        char(36) request_id "必填"
        boolean deleted "必填"
        timestamp(3) created_at "必填"
    }
    %% 房源收藏
    property_post_favorite {
        bigint property_id PK,FK "必填"
        bigint user_id PK,FK "必填"
        timestamp(3) created_at "必填"
    }
    %% 房源点赞
    property_post_like {
        bigint property_id PK,FK "必填"
        bigint user_id PK,FK "必填"
        timestamp(3) created_at "必填"
    }
    %% 房源
    rental_property {
        bigint id PK "必填"
    }
    %% 出租单元
    rental_unit {
        bigint id PK "必填"
    }
    %% 帖子浏览
    user_post_view {
        bigint user_id PK,FK "必填"
        bigint post_id PK,FK "必填"
        timestamp(3) viewed_at "必填"
    }
    %% 房源浏览
    user_property_view {
        bigint user_id PK,FK "必填"
        bigint property_id PK,FK "必填"
        timestamp(3) viewed_at "必填"
    }
    rental_unit ||..o{ cooperation : "unit_id"
    app_user ||..o{ cooperation : "owner_user_id"
    app_user ||..o{ cooperation : "creator_user_id"
    app_user ||..o{ community_post : "author_user_id"
    cooperation |o..o{ community_post : "cooperation_id"
    app_user ||..o{ promotion_touch : "tenant_user_id"
    community_post ||..o{ promotion_touch : "post_id"
    cooperation ||..o{ promotion_touch : "cooperation_id"
    rental_unit ||..o{ promotion_touch : "unit_id"
    community_post ||--o| post_region : "post_id"
    app_user ||--o{ user_post_view : "user_id"
    community_post ||--o{ user_post_view : "post_id"
    app_user ||--o{ user_property_view : "user_id"
    rental_property ||--o{ user_property_view : "property_id"
    rental_property ||..o{ property_post_comment : "property_id"
    app_user ||..o{ property_post_comment : "author_user_id"
    property_post_comment ||--o| property_comment_reply : "comment_id"
    property_post_comment ||..o{ property_comment_reply : "reply_to_comment_id"
    rental_property ||--o{ property_post_like : "property_id"
    app_user ||--o{ property_post_like : "user_id"
    rental_property ||--o{ property_post_favorite : "property_id"
    app_user ||--o{ property_post_favorite : "user_id"
```

联合唯一约束：

- `cooperation(creator_user_id, request_id)`
- `cooperation(unit_id, active_creator)`
- `property_post_comment(property_id, author_user_id, request_id)`

## 4. 预约与预约款

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
    }
    %% 到场计奖窗口
    attendance_window {
        bigint tenant_user_id PK,FK "必填"
        bigint verified_owner_id PK,FK "必填"
        timestamp(3) window_started_at "必填"
        bigint first_booking_id FK "必填"
    }
    %% 看房预约
    booking {
        bigint id PK "必填"
        bigint unit_id FK "必填"
        bigint property_id FK "必填"
        bigint tenant_user_id FK "必填"
        bigint owner_user_id FK "必填"
        bigint verified_owner_id FK "必填"
        char(36) request_id "必填"
        timestamp(3) starts_at "必填"
        varchar(16) status "必填"
        bigint version "必填"
        json property_snapshot_json "必填"
        json source_json "可空"
        bigint arrival_reservation_id FK "可空"
        timestamp(3) payment_deadline "可空"
        timestamp(3) arrived_at "可空"
        char(64) arrival_code_hash "可空"
        timestamp(3) code_expires_at "可空"
        varchar(1000) review_reason "必填"
        timestamp(3) no_show_reported_at "可空"
        timestamp(3) created_at "必填"
    }
    %% 预约延时消息发件箱
    booking_outbox {
        bigint booking_id PK,FK "必填"
        timestamp(3) deliver_at "必填"
        boolean sent "必填"
        int attempts "必填"
        timestamp(3) sent_at "可空"
    }
    %% 预约付款
    booking_payment {
        bigint booking_id PK,FK "必填"
        bigint amount_fen "必填"
        varchar(16) status "必填"
        timestamp(3) paid_at "必填"
        timestamp(3) disposed_at "可空"
    }
    %% 预约款资金流向
    deposit_entry {
        bigint id PK "必填"
        bigint transaction_id FK,UK "必填"
        varchar(32) from_id "必填"
        varchar(32) to_id "必填"
        enum kind FK "必填 / 取值 PAY/REFUND/RENT_CREDIT/COMPENSATE"
        bigint amount_fen "必填"
    }
    %% 预约款流水
    deposit_transaction {
        bigint id PK "必填"
        bigint booking_id FK "必填"
        enum kind "必填 / 取值 PAY/REFUND/RENT_CREDIT/COMPENSATE"
        varchar(96) operation_key UK "必填"
        bigint amount_fen "必填"
        varchar(500) reason "必填"
        timestamp(3) created_at "必填"
    }
    %% 房源
    rental_property {
        bigint id PK "必填"
    }
    %% 出租单元
    rental_unit {
        bigint id PK "必填"
    }
    %% 认证房东身份
    verified_owner {
        bigint id PK "必填"
    }
    %% 奖励资金预留
    wallet_reservation {
        bigint id PK "必填"
    }
    rental_unit ||..o{ booking : "unit_id"
    rental_property ||..o{ booking : "property_id"
    app_user ||..o{ booking : "tenant_user_id"
    app_user ||..o{ booking : "owner_user_id"
    verified_owner ||..o{ booking : "verified_owner_id"
    wallet_reservation |o..o{ booking : "arrival_reservation_id"
    booking ||--o| booking_payment : "booking_id"
    booking ||..o{ deposit_transaction : "booking_id"
    deposit_transaction ||..o| deposit_entry : "transaction_id,kind"
    app_user ||--o{ attendance_window : "tenant_user_id"
    verified_owner ||--o{ attendance_window : "verified_owner_id"
    booking ||..o{ attendance_window : "first_booking_id"
    booking ||--o| booking_outbox : "booking_id"
```

联合唯一约束：

- `booking(tenant_user_id, request_id)`
- `deposit_transaction(booking_id, kind)`
- `deposit_transaction(id, kind)`

## 5. 租赁意向与奖励

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
    }
    %% 看房预约
    booking {
        bigint id PK "必填"
    }
    %% 预约款流水
    deposit_transaction {
        bigint id PK "必填"
    }
    %% 租赁合同
    lease_contract {
        bigint id PK "必填"
        bigint intent_id FK,UK "必填"
        bigint unit_id FK "必填"
        bigint owner_user_id FK "必填"
        bigint tenant_user_id FK "必填"
        varchar(32) owner_username "必填"
        varchar(32) tenant_username "必填"
        bigint monthly_rent_fen "必填"
        date start_date "必填"
        date end_date "必填"
        int term_months "必填"
        int payment_cycle_months "必填"
        text body_text "必填"
        char(64) body_sha256 "必填"
        varchar(24) status "必填"
        timestamp(3) deadline "必填"
        timestamp(3) owner_signed_at "必填"
        timestamp(3) tenant_signed_at "可空"
        varchar(32) tenant_signature "可空"
        bigint version "必填"
        timestamp(3) created_at "必填"
    }
    %% 租赁意向
    lease_intent {
        bigint id PK "必填"
        bigint booking_id FK "必填"
        bigint unit_id FK "必填"
        bigint tenant_user_id FK "必填"
        bigint owner_user_id FK "必填"
        json source_json "可空"
        bigint deal_reservation_id FK "可空"
        varchar(16) status "必填"
        boolean owner_confirmed "必填"
        boolean tenant_confirmed "必填"
        json owner_evidence_json "必填"
        json tenant_evidence_json "必填"
        timestamp(3) deadline "必填"
        bigint version "必填"
        varchar(1000) review_reason "必填"
        timestamp(3) created_at "必填"
        bigint active_unit UK "可空 / 生成列"
    }
    %% 租金账单
    rent_bill {
        bigint id PK "必填"
        bigint contract_id FK "必填"
        int period_no "必填"
        date period_start "必填"
        date period_end "必填"
        timestamp(3) due_at "必填"
        bigint amount_fen "必填"
        varchar(16) status "必填"
        timestamp(3) paid_at "可空"
        timestamp(3) notified_at "可空"
    }
    %% 租金付款
    rent_payment {
        bigint id PK "必填"
        bigint bill_id FK,UK "必填"
        bigint tenant_user_id FK "必填"
        bigint owner_user_id FK "必填"
        char(36) request_id "必填"
        bigint amount_fen "必填"
        bigint credit_fen "必填"
        bigint paid_fen "必填"
        bigint deposit_transaction_id FK,UK "可空"
        timestamp(3) created_at "必填"
    }
    %% 出租单元
    rental_unit {
        bigint id PK "必填"
    }
    %% 推广奖励
    reward_claim {
        bigint id PK "必填"
        bigint booking_id FK "必填"
        bigint intent_id FK "可空"
        varchar(24) kind "必填"
        bigint owner_user_id FK "必填"
        bigint creator_user_id FK "必填"
        bigint reservation_id FK,UK "必填"
        bigint gross_fen "必填"
        bigint fee_fen "必填"
        bigint net_fen "必填"
        varchar(16) status "必填"
        timestamp(3) eligible_at "必填"
        varchar(1000) reason "必填"
        timestamp(3) settled_at "可空"
    }
    %% 奖励冲正
    reward_reversal {
        bigint reward_id PK,FK "必填"
        bigint reviewer_user_id FK "必填"
        varchar(1000) reason "必填"
        timestamp(3) created_at "必填"
    }
    %% 奖励资金预留
    wallet_reservation {
        bigint id PK "必填"
    }
    booking ||..o{ lease_intent : "booking_id"
    rental_unit ||..o{ lease_intent : "unit_id"
    app_user ||..o{ lease_intent : "tenant_user_id"
    app_user ||..o{ lease_intent : "owner_user_id"
    wallet_reservation |o..o{ lease_intent : "deal_reservation_id"
    booking ||..o{ reward_claim : "booking_id"
    lease_intent |o..o{ reward_claim : "intent_id"
    app_user ||..o{ reward_claim : "owner_user_id"
    app_user ||..o{ reward_claim : "creator_user_id"
    wallet_reservation ||..o| reward_claim : "reservation_id"
    reward_claim ||--o| reward_reversal : "reward_id"
    app_user ||..o{ reward_reversal : "reviewer_user_id"
    lease_intent ||..o| lease_contract : "intent_id"
    rental_unit ||..o{ lease_contract : "unit_id"
    app_user ||..o{ lease_contract : "owner_user_id"
    app_user ||..o{ lease_contract : "tenant_user_id"
    lease_contract ||..o{ rent_bill : "contract_id"
    rent_bill ||..o| rent_payment : "bill_id"
    app_user ||..o{ rent_payment : "tenant_user_id"
    app_user ||..o{ rent_payment : "owner_user_id"
    deposit_transaction |o..o| rent_payment : "deposit_transaction_id"
```

联合唯一约束：

- `reward_claim(booking_id, kind)`
- `rent_bill(contract_id, period_no)`
- `rent_payment(tenant_user_id, request_id)`

## 6. 推广钱包

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
    }
    %% 推广钱包账户
    wallet_account {
        bigint id PK "必填"
        varchar(64) account_code UK "必填"
        bigint owner_user_id FK,UK "可空"
        varchar(24) account_type "必填"
        char(3) currency "必填"
        bigint available_fen "必填"
        bigint frozen_fen "必填"
        bigint version "必填"
        timestamp(3) created_at "必填"
        timestamp(3) updated_at "必填"
    }
    %% 钱包分录
    wallet_entry {
        bigint id PK "必填"
        bigint transaction_id FK "必填"
        bigint account_id FK "必填"
        int entry_number "必填"
        varchar(16) bucket "必填"
        bigint delta_fen "必填"
        bigint balance_after "必填"
        timestamp(3) created_at "必填"
    }
    %% 奖励资金预留
    wallet_reservation {
        bigint id PK "必填"
        bigint account_id FK "必填"
        varchar(24) purpose "必填"
        varchar(96) business_key "必填"
        bigint amount_fen "必填"
        varchar(16) status "必填"
        bigint reserve_transaction_id FK,UK "必填"
        bigint release_transaction_id FK,UK "可空"
        timestamp(3) created_at "必填"
        timestamp(3) released_at "可空"
        varchar(96) settlement_key "可空"
    }
    %% 钱包流水
    wallet_transaction {
        bigint id PK "必填"
        varchar(160) operation_key UK "必填"
        char(64) request_hash "必填"
        bigint account_id FK "必填"
        varchar(24) kind "必填"
        varchar(32) business_type "必填"
        varchar(96) business_key "必填"
        bigint amount_fen "必填"
        bigint available_after "必填"
        bigint frozen_after "必填"
        varchar(200) note "必填"
        timestamp(3) created_at "必填"
    }
    app_user |o..o| wallet_account : "owner_user_id"
    wallet_account ||..o{ wallet_transaction : "account_id"
    wallet_transaction ||..o{ wallet_entry : "transaction_id"
    wallet_account ||..o{ wallet_entry : "account_id"
    wallet_account ||..o{ wallet_reservation : "account_id"
    wallet_transaction ||..o| wallet_reservation : "reserve_transaction_id"
    wallet_transaction |o..o| wallet_reservation : "release_transaction_id"
```

联合唯一约束：

- `wallet_entry(transaction_id, entry_number)`
- `wallet_entry(transaction_id, account_id, bucket)`
- `wallet_reservation(account_id, purpose, business_key)`

## 7. 通知、咨询与运营

```mermaid
erDiagram
    %% 用户账号
    app_user {
        bigint id PK "必填"
    }
    %% 社区帖子
    community_post {
        bigint id PK "必填"
    }
    %% 咨询留言
    consultation_message {
        bigint id PK "必填"
        bigint conversation_id FK "必填"
        bigint sender_user_id FK "必填"
        varchar(1000) body "必填"
        char(36) request_id "必填"
        timestamp(3) created_at "必填"
    }
    %% 咨询会话
    conversation {
        bigint id PK "必填"
        bigint user_low FK "必填"
        bigint user_high FK "必填"
        varchar(16) context_type "必填"
        bigint context_id "必填"
    }
    %% 通知
    notification {
        bigint id PK "必填"
        bigint user_id FK "必填"
        bigint event_id FK "可空"
        varchar(200) title "必填"
        varchar(32) subject_type "必填"
        bigint subject_id "必填"
        timestamp(3) read_at "可空"
        timestamp(3) created_at "必填"
    }
    %% 业务操作事件
    operation_event {
        bigint id PK "必填"
        bigint actor_user_id FK "可空"
        varchar(16) actor_kind "必填"
        varchar(32) subject_type "必填"
        bigint subject_id "必填"
        varchar(40) action "必填"
        varchar(1000) detail "必填"
        timestamp(3) created_at "必填"
    }
    %% 帖子收藏
    post_favorite {
        bigint user_id PK,FK "必填"
        bigint post_id PK,FK "必填"
        timestamp(3) created_at "必填"
    }
    %% 房源评论
    property_post_comment {
        bigint id PK "必填"
    }
    %% 房源
    rental_property {
        bigint id PK "必填"
    }
    %% 互动通知
    social_notification {
        bigint id PK "必填"
        bigint recipient_user_id FK "必填"
        bigint actor_user_id FK "必填"
        varchar(16) kind "必填"
        bigint property_id FK "可空"
        bigint comment_id FK "可空"
        timestamp(3) read_at "可空"
        timestamp(3) created_at "必填"
    }
    %% 运营申诉
    support_case {
        bigint id PK "必填"
        bigint reporter_user_id FK "必填"
        varchar(16) subject_type "必填"
        bigint subject_id "必填"
        varchar(1000) reason "必填"
        json evidence_json "必填"
        varchar(16) status "必填"
        varchar(1000) resolution "必填"
        bigint reviewer_user_id FK "可空"
        bigint version "必填"
        timestamp(3) created_at "必填"
        timestamp(3) resolved_at "可空"
    }
    %% 用户关注
    user_follow {
        bigint follower_user_id PK,FK "必填"
        bigint followed_user_id PK,FK "必填"
        timestamp(3) created_at "必填"
    }
    app_user |o..o{ operation_event : "actor_user_id"
    app_user ||..o{ notification : "user_id"
    operation_event |o..o{ notification : "event_id"
    app_user ||..o{ conversation : "user_low"
    app_user ||..o{ conversation : "user_high"
    conversation ||..o{ consultation_message : "conversation_id"
    app_user ||..o{ consultation_message : "sender_user_id"
    app_user ||--o{ post_favorite : "user_id"
    community_post ||--o{ post_favorite : "post_id"
    app_user ||..o{ support_case : "reporter_user_id"
    app_user |o..o{ support_case : "reviewer_user_id"
    app_user ||--o{ user_follow : "follower_user_id"
    app_user ||--o{ user_follow : "followed_user_id"
    app_user ||..o{ social_notification : "recipient_user_id"
    app_user ||..o{ social_notification : "actor_user_id"
    rental_property |o..o{ social_notification : "property_id"
    property_post_comment |o..o{ social_notification : "comment_id"
```

联合唯一约束：

- `notification(user_id, event_id)`
- `conversation(user_low, user_high, context_type, context_id)`
- `consultation_message(sender_user_id, request_id)`

## 不属于数据库外键的业务引用

这些字段由业务代码解析或校验，不能当成数据库已建立的外键。

| 引用位置 | 关联对象与含义 |
| --- | --- |
| `owner_application.identity_file_ids_json` | 指向 `file_object` 的认证材料 ID 列表 |
| `property_revision.snapshot_json` | 保存房源标题、地址、描述、出租单元详情，以及产权文件和图片 ID；通过 `input.ownershipFileId`、`input.photoFileIds` 引用文件 |
| `rental_property.revision_number` | 与房源 ID 一起由代码定位当前 `property_revision`，没有复合外键 |
| `community_post.photo_ids_json` | 指向 `file_object` 的帖子图片 ID 列表 |
| `lease_intent.owner_evidence_json / tenant_evidence_json`、`support_case.evidence_json` | 指向 `file_object` 的证据文件 ID 列表 |
| `booking.property_snapshot_json` | 预约创建时保存的房源版本内容 |
| `booking.source_json / lease_intent.source_json` | 推广归因快照，含触点、帖子、合作、创作者及奖励报价 |
| `review_event.subject_type + subject_id` | `OWNER` 指向 `owner_application`，`PROPERTY` 指向 `rental_property`；版本号另存于 `revision_number` |
| `operation_event / notification` 的 `subject_type + subject_id` | 多态业务对象引用 |
| `conversation.context_type + context_id` | 指向房源（`PROPERTY`）或帖子（`POST`） |
| `support_case.subject_type + subject_id` | 指向帖子、预约、租赁意向或奖励 |
| `wallet_transaction.business_type + business_key`、`wallet_reservation.business_key / settlement_key` | 业务关联键或结算键，未定义数据库外键 |
| `deposit_entry.from_id / to_id` | 用户ID的十进制字符串或固定平台标识 `PLATFORM_ESCROW`；由服务端依据预约确定，未建立用户外键 |

## 容易误读的关系

- `user_role` 以 `(user_id, role)` 为复合主键，角色是枚举值，当前没有独立的角色表。
- 一个账号最多一条房东档案；同一 `verified_owner` 可对应多个账号档案，`owner_profile.verified_owner_id` 没有唯一键。
- 一个用户最多一个用户钱包；系统清算账户和平台服务费账户的 `owner_user_id` 为空。
- `booking_payment`、`booking_outbox` 分别与预约为 1:0..1；`reward_reversal` 与奖励为 1:0..1。
- `lease_intent.booking_id` 没有唯一键，所以预约与意向在数据库层面是 1:N；`active_unit` 的生成列唯一键限制的是每个出租单元的有效意向。
- 预约的 `arrival_reservation_id` 和意向的 `deal_reservation_id` 没有唯一键；奖励的 `reservation_id` 有唯一键，因此一条资金预留最多关联一条奖励。
- `attendance_window` 以 `(tenant_user_id, verified_owner_id)` 为主键，同一租客与认证房东身份组合最多一条窗口记录。
- 预约款使用 `booking_payment / deposit_transaction / deposit_entry` 独立记账，每笔流水最多对应一条资金流向记录；两表 `kind` 为相同的 MySQL ENUM，联合外键约束 `(transaction_id, kind)`。支付为租客到平台；退款为平台到租客；抵租和补偿为平台到房东。旧分录归档表不属于新库建表结构，迁移见 `runbook.md`。推广资金仍使用钱包双分录。

## 结构来源

- [create_booking_tables.sql](../infra/sql/create_booking_tables.sql)
- [create_contract_rent_tables.sql](../infra/sql/create_contract_rent_tables.sql)
- [create_discovery_tables.sql](../infra/sql/create_discovery_tables.sql)
- [create_file_object_table.sql](../infra/sql/create_file_object_table.sql)
- [create_owner_catalog_tables.sql](../infra/sql/create_owner_catalog_tables.sql)
- [create_promotion_tables.sql](../infra/sql/create_promotion_tables.sql)
- [create_property_post_tables.sql](../infra/sql/create_property_post_tables.sql)
- [create_social_notification_tables.sql](../infra/sql/create_social_notification_tables.sql)
- [create_support_tables.sql](../infra/sql/create_support_tables.sql)
- [create_user_tables.sql](../infra/sql/create_user_tables.sql)
- [create_wallet_tables.sql](../infra/sql/create_wallet_tables.sql)
- [extend_wallet_for_rewards.sql](../infra/sql/extend_wallet_for_rewards.sql)

重新生成：`python docs/diagrams/generate_er.py`（绘制 PNG/SVG 需安装 matplotlib，并可访问 Windows 微软雅黑字体）。
