-- 享租客 MySQL 8.4 数据库结构
-- 在客户端选择目标数据库后执行。项目的 Docker Compose 默认创建 enjoy_rent。
-- 用于新库初始化，可在同一版本的库中重复执行。旧版表的变更由对应迁移脚本处理。
-- 钱包清算账户和平台费账户需在启用相关业务前单独初始化。

SET NAMES utf8mb4;
SET SESSION time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS maintenance_gate (
    resource_name VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY
) ENGINE=InnoDB;
INSERT IGNORE INTO maintenance_gate(resource_name) VALUES ('rental_property');

-- 用户与角色

CREATE TABLE IF NOT EXISTS app_user (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    username VARCHAR(32) NOT NULL COMMENT '用户名，大小写不敏感',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt密码哈希',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '账号是否启用',
    created_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',

    PRIMARY KEY (id),
    UNIQUE KEY uk_app_user_username (username),
    CONSTRAINT ck_app_user_enabled CHECK (enabled IN (0, 1))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '用户账号';

CREATE TABLE IF NOT EXISTS user_role (
    user_id BIGINT NOT NULL COMMENT '用户ID',
    role VARCHAR(20) NOT NULL COMMENT '角色编码',
    created_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3) COMMENT '角色授予时间',

    PRIMARY KEY (user_id, role),
    CONSTRAINT fk_user_role_user
        FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT ck_user_role_role
        CHECK (role IN ('TENANT', 'OWNER', 'CREATOR', 'ADMIN'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '用户角色';

-- 文件元数据

CREATE TABLE IF NOT EXISTS file_object (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '文件ID',

    uploader_user_id BIGINT NOT NULL COMMENT '上传用户ID，由登录身份确定',

    storage_key VARCHAR(255)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL COMMENT '后端生成的存储键，不使用用户文件名作为路径',

    original_filename VARCHAR(255) NOT NULL COMMENT '原始文件名，仅用于展示',

    media_type VARCHAR(100)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL COMMENT '后端校验后的文件媒体类型',

    size_bytes BIGINT NOT NULL COMMENT '文件大小，单位字节',

    sha256 CHAR(64)
        CHARACTER SET ascii COLLATE ascii_bin
        DEFAULT NULL COMMENT '后端计算的文件内容哈希',

    visibility VARCHAR(16)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PRIVATE' COMMENT '访问分类：PUBLIC、PRIVATE',

    purpose VARCHAR(32)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL COMMENT '文件用途',

    status VARCHAR(16)
        CHARACTER SET ascii COLLATE ascii_bin
        NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING、READY、FAILED、DELETED',

    created_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',

    updated_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',

    PRIMARY KEY (id),

    UNIQUE KEY uk_file_object_storage_key (storage_key),

    KEY idx_file_object_uploader_purpose (
        uploader_user_id, purpose, created_at, id
    ),

    CONSTRAINT fk_file_object_uploader
        FOREIGN KEY (uploader_user_id) REFERENCES app_user (id),

    CONSTRAINT ck_file_object_size
        CHECK (size_bytes > 0),

    CONSTRAINT ck_file_object_visibility
        CHECK (visibility IN ('PUBLIC', 'PRIVATE')),

    CONSTRAINT ck_file_object_purpose
        CHECK (
            purpose IN (
                'OWNER_IDENTITY',
                'PROPERTY_OWNERSHIP',
                'LEASE_EVIDENCE',
                'PUBLIC_IMAGE'
            )
        ),

    CONSTRAINT ck_file_object_status
        CHECK (status IN ('PENDING', 'READY', 'FAILED', 'DELETED')),

    -- 私有凭证不能被标记为公开文件。
    CONSTRAINT ck_file_object_access
        CHECK (
            (purpose = 'PUBLIC_IMAGE' AND visibility = 'PUBLIC')
            OR
            (
                purpose IN (
                    'OWNER_IDENTITY',
                    'PROPERTY_OWNERSHIP',
                    'LEASE_EVIDENCE'
                )
                AND visibility = 'PRIVATE'
            )
        ),

    -- 文件就绪前，必须完成内容哈希计算。
    CONSTRAINT ck_file_object_ready
        CHECK (status <> 'READY' OR sha256 IS NOT NULL)

) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '文件元数据';

-- 产权人与房源

CREATE TABLE IF NOT EXISTS verified_owner (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    identity_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legal_name VARCHAR(80) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_verified_identity (identity_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS owner_profile (
    user_id BIGINT NOT NULL PRIMARY KEY,
    verified_owner_id BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    FOREIGN KEY (verified_owner_id) REFERENCES verified_owner(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS owner_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    applicant_user_id BIGINT NOT NULL,
    legal_name VARCHAR(80) NOT NULL,
    identity_file_ids_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    review_reason VARCHAR(500) NULL,
    reviewer_user_id BIGINT NULL,
    verified_owner_id BIGINT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reviewed_at TIMESTAMP(3) NULL,
    pending_user_id BIGINT GENERATED ALWAYS AS (CASE WHEN status='PENDING' THEN applicant_user_id ELSE NULL END) STORED,
    UNIQUE KEY uk_owner_pending (pending_user_id),
    KEY idx_owner_applicant (applicant_user_id,id),
    KEY idx_owner_review_queue (status,id),
    FOREIGN KEY (applicant_user_id) REFERENCES app_user(id),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    FOREIGN KEY (verified_owner_id) REFERENCES verified_owner(id),
    CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    CHECK (JSON_LENGTH(identity_file_ids_json) BETWEEN 1 AND 3),
    CHECK ((status='PENDING' AND reviewer_user_id IS NULL AND reviewed_at IS NULL)
        OR (status<>'PENDING' AND reviewer_user_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (status<>'APPROVED' OR verified_owner_id IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS review_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    subject_type VARCHAR(16) NOT NULL,
    subject_id BIGINT NOT NULL,
    revision_number INT NOT NULL,
    reviewer_user_id BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_review_once (subject_type,subject_id,revision_number),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    CHECK (subject_type IN ('OWNER','PROPERTY')),
    CHECK (decision IN ('APPROVED','REJECTED')),
    CHECK (revision_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS rental_property (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    verified_owner_id BIGINT NOT NULL,
    rental_mode VARCHAR(16) NOT NULL,
    address_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    published BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    revision_number INT NOT NULL DEFAULT 1,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_property_owner (owner_user_id,id),
    KEY idx_property_public (published,status,id),
    UNIQUE KEY uk_owner_property_address (verified_owner_id,address_key),
    FOREIGN KEY (owner_user_id) REFERENCES app_user(id),
    FOREIGN KEY (verified_owner_id) REFERENCES verified_owner(id),
    CHECK (rental_mode IN ('WHOLE','ROOM')),
    CHECK (status IN ('DRAFT','PENDING','APPROVED','REJECTED')),
    CHECK (published IN (0,1)),
    CHECK (published=FALSE OR status='APPROVED'),
    CHECK (version>=0 AND revision_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS rental_unit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    unit_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_property_unit (property_id,unit_code),
    FOREIGN KEY (property_id) REFERENCES rental_property(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS property_revision (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    revision_number INT NOT NULL,
    snapshot_json JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_property_revision (property_id,revision_number),
    FOREIGN KEY (property_id) REFERENCES rental_property(id),
    CHECK (revision_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 推广钱包

CREATE TABLE IF NOT EXISTS wallet_account (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_code VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_user_id BIGINT NULL,
    account_type VARCHAR(24) NOT NULL,
    currency CHAR(3) NOT NULL DEFAULT 'CNY',
    available_fen BIGINT NOT NULL DEFAULT 0,
    frozen_fen BIGINT NOT NULL DEFAULT 0,
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_wallet_code (account_code),
    UNIQUE KEY uk_wallet_user (owner_user_id),
    CONSTRAINT fk_wallet_user FOREIGN KEY (owner_user_id) REFERENCES app_user(id),
    CONSTRAINT ck_wallet_type CHECK ((account_type='USER' AND owner_user_id IS NOT NULL AND account_code=CONCAT('USER:',owner_user_id))
        OR (account_type='SIMULATION_CLEARING' AND owner_user_id IS NULL AND account_code='SYSTEM:SIMULATION_CLEARING')
        OR (account_type='PLATFORM_FEE' AND owner_user_id IS NULL AND account_code='SYSTEM:PLATFORM_FEE')),
    CONSTRAINT ck_wallet_currency CHECK (currency='CNY'),
    CONSTRAINT ck_wallet_version CHECK (version>=0),
    CONSTRAINT ck_wallet_balances CHECK ((account_type='USER' AND available_fen>=0 AND frozen_fen>=0
        AND available_fen+frozen_fen<=1000000000000)
        OR (account_type='SIMULATION_CLEARING' AND frozen_fen=0)
        OR (account_type='PLATFORM_FEE' AND available_fen>=0 AND frozen_fen=0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS wallet_transaction (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    operation_key VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    account_id BIGINT NOT NULL,
    kind VARCHAR(24) NOT NULL,
    business_type VARCHAR(32) NOT NULL,
    business_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    amount_fen BIGINT NOT NULL,
    available_after BIGINT NOT NULL,
    frozen_after BIGINT NOT NULL,
    note VARCHAR(200) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_wallet_operation (operation_key),
    KEY idx_wallet_transaction_account (account_id,id),
    CONSTRAINT fk_wallet_transaction_account FOREIGN KEY (account_id) REFERENCES wallet_account(id),
    CONSTRAINT ck_wallet_transaction_kind CHECK (kind IN ('SIMULATED_TOP_UP','RESERVE','RELEASE','REWARD_NET','REWARD_FEE','REVERSAL')),
    CONSTRAINT ck_wallet_transaction_amount CHECK (amount_fen>0 AND amount_fen<=1000000000000),
    CONSTRAINT ck_wallet_transaction_balance CHECK (available_after>=0 AND frozen_after>=0
        AND available_after+frozen_after<=1000000000000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS wallet_entry (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    transaction_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    entry_number INT NOT NULL,
    bucket VARCHAR(16) NOT NULL,
    delta_fen BIGINT NOT NULL,
    balance_after BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_wallet_entry_number (transaction_id,entry_number),
    UNIQUE KEY uk_wallet_entry_bucket (transaction_id,account_id,bucket),
    KEY idx_wallet_entry_account (account_id,bucket,id),
    CONSTRAINT fk_wallet_entry_transaction FOREIGN KEY (transaction_id) REFERENCES wallet_transaction(id),
    CONSTRAINT fk_wallet_entry_account FOREIGN KEY (account_id) REFERENCES wallet_account(id),
    CONSTRAINT ck_wallet_entry_number CHECK (entry_number IN (1,2)),
    CONSTRAINT ck_wallet_entry_bucket CHECK (bucket IN ('AVAILABLE','FROZEN')),
    CONSTRAINT ck_wallet_entry_delta CHECK (delta_fen<>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS wallet_reservation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    account_id BIGINT NOT NULL,
    purpose VARCHAR(24) NOT NULL,
    business_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    amount_fen BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    reserve_transaction_id BIGINT NOT NULL,
    release_transaction_id BIGINT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    released_at TIMESTAMP(3) NULL,
    settlement_key VARCHAR(96) NULL,
    UNIQUE KEY uk_wallet_business_reserve (account_id,purpose,business_key),
    UNIQUE KEY uk_wallet_reserve_transaction (reserve_transaction_id),
    UNIQUE KEY uk_wallet_release_transaction (release_transaction_id),
    KEY idx_wallet_reservation_account (account_id,id),
    CONSTRAINT fk_wallet_reservation_account FOREIGN KEY (account_id) REFERENCES wallet_account(id),
    CONSTRAINT fk_wallet_reserve_transaction FOREIGN KEY (reserve_transaction_id) REFERENCES wallet_transaction(id),
    CONSTRAINT fk_wallet_release_transaction FOREIGN KEY (release_transaction_id) REFERENCES wallet_transaction(id),
    CONSTRAINT ck_wallet_reservation_purpose CHECK (purpose IN ('ARRIVAL_REWARD','DEAL_REWARD')),
    CONSTRAINT ck_wallet_reservation_amount CHECK (amount_fen>0 AND amount_fen<=1000000000000),
    CONSTRAINT ck_wallet_reservation_state CHECK ((status='RESERVED' AND release_transaction_id IS NULL AND released_at IS NULL AND settlement_key IS NULL)
        OR (status='RELEASED' AND release_transaction_id IS NOT NULL AND released_at IS NOT NULL AND settlement_key IS NULL)
        OR (status='SETTLED' AND release_transaction_id IS NULL AND released_at IS NOT NULL AND settlement_key IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 创作者、推广合作与操作审计

CREATE TABLE IF NOT EXISTS creator_profile (
 user_id BIGINT PRIMARY KEY, display_name VARCHAR(40) NOT NULL, bio VARCHAR(500) NOT NULL,
 rules_version VARCHAR(24) NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS cooperation (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, unit_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 creator_user_id BIGINT NOT NULL, arrival_fen BIGINT NOT NULL, deal_fen BIGINT NOT NULL,
 fee_per_mille INT NOT NULL DEFAULT 6, rules_version VARCHAR(24) NOT NULL,
 expires_at TIMESTAMP(3) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'PENDING', version BIGINT NOT NULL DEFAULT 0,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reason VARCHAR(500) NOT NULL DEFAULT '', accepted_at TIMESTAMP(3) NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 active_creator BIGINT GENERATED ALWAYS AS(CASE WHEN status IN ('PENDING','ACTIVE') THEN creator_user_id ELSE NULL END) STORED,
 UNIQUE KEY uk_cooperation_request(creator_user_id,request_id), UNIQUE KEY uk_cooperation_open(unit_id,active_creator),
 KEY idx_cooperation_owner(owner_user_id,id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(creator_user_id) REFERENCES app_user(id),
 CHECK(owner_user_id<>creator_user_id), CHECK(arrival_fen BETWEEN 0 AND 100000000 AND deal_fen BETWEEN 0 AND 100000000),
 CHECK(arrival_fen+deal_fen>0), CHECK(fee_per_mille=6), CHECK(status IN ('PENDING','ACTIVE','REJECTED','REVOKED','EXPIRED')),
 CHECK(version>=0), CHECK(status<>'ACTIVE' OR accepted_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @home_search_saved_stopword = @@SESSION.innodb_ft_enable_stopword;
SET SESSION innodb_ft_enable_stopword = OFF;
CREATE TABLE IF NOT EXISTS community_post (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, author_user_id BIGINT NOT NULL, title VARCHAR(100) NOT NULL,
 body TEXT NOT NULL, photo_ids_json JSON NOT NULL, cooperation_id BIGINT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PUBLIC', version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(author_user_id) REFERENCES app_user(id), FOREIGN KEY(cooperation_id) REFERENCES cooperation(id),
 KEY idx_post_public(status,id), KEY idx_post_author(author_user_id,id),
 FULLTEXT KEY ft_home_post_text (title,body) WITH PARSER ngram,
 CHECK(status IN ('PUBLIC','HIDDEN')), CHECK(JSON_LENGTH(photo_ids_json)<=9)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SET SESSION innodb_ft_enable_stopword = @home_search_saved_stopword;

CREATE TABLE IF NOT EXISTS creator_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    applicant_user_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(40) NOT NULL,
    bio VARCHAR(500) NOT NULL DEFAULT '',
    sample_type VARCHAR(8) NOT NULL,
    post_id BIGINT NULL,
    sample_title VARCHAR(100) NOT NULL,
    sample_body TEXT NOT NULL,
    photo_ids_json JSON NOT NULL,
    draft_title VARCHAR(100) NOT NULL DEFAULT '',
    draft_body TEXT NOT NULL,
    agree_rules BOOLEAN NOT NULL,
    rules_version VARCHAR(24) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reviewer_user_id BIGINT NULL,
    review_reason VARCHAR(500) NULL,
    reviewed_at TIMESTAMP(3) NULL,
    pending_applicant BIGINT GENERATED ALWAYS AS (CASE WHEN status='PENDING' THEN applicant_user_id END) STORED,
    UNIQUE KEY uk_creator_application_pending (pending_applicant),
    UNIQUE KEY uk_creator_application_request (applicant_user_id, request_id),
    KEY idx_creator_application_applicant (applicant_user_id, id),
    KEY idx_creator_application_status (status, id),
    FOREIGN KEY (applicant_user_id) REFERENCES app_user(id),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    FOREIGN KEY (post_id) REFERENCES community_post(id),
    CHECK (agree_rules = TRUE),
    CHECK ((sample_type='DRAFT' AND post_id IS NULL) OR (sample_type='POST' AND post_id IS NOT NULL)),
    CHECK (JSON_TYPE(photo_ids_json)='ARRAY' AND JSON_LENGTH(photo_ids_json)<=9),
    CHECK ((status='PENDING' AND reviewer_user_id IS NULL AND reviewed_at IS NULL)
        OR (status IN ('APPROVED','REJECTED') AND reviewer_user_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (status<>'REJECTED' OR (review_reason IS NOT NULL AND CHAR_LENGTH(TRIM(review_reason))>0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS promotion_touch (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 cooperation_id BIGINT NOT NULL, unit_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id),
 FOREIGN KEY(cooperation_id) REFERENCES cooperation(id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 KEY idx_touch_source(tenant_user_id,unit_id,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS operation_event (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, actor_user_id BIGINT NULL, actor_kind VARCHAR(16) NOT NULL, subject_type VARCHAR(32) NOT NULL,
 subject_id BIGINT NOT NULL, action VARCHAR(40) NOT NULL, detail VARCHAR(1000) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(actor_user_id) REFERENCES app_user(id), KEY idx_event_subject(subject_type,subject_id,id),
 CHECK((actor_kind='USER' AND actor_user_id IS NOT NULL) OR (actor_kind='SYSTEM' AND actor_user_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 帖子地区与浏览记录

CREATE TABLE IF NOT EXISTS post_region (
 post_id BIGINT PRIMARY KEY, province VARCHAR(50) NOT NULL, city VARCHAR(50) NOT NULL, district VARCHAR(50) NOT NULL,
 FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_post_view (
 user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 viewed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,post_id), FOREIGN KEY(user_id) REFERENCES app_user(id),
 FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_property_view (
 user_id BIGINT NOT NULL, property_id BIGINT NOT NULL,
 viewed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,property_id), FOREIGN KEY(user_id) REFERENCES app_user(id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 预约、预约款、租赁意向与奖励

CREATE TABLE IF NOT EXISTS booking (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, unit_id BIGINT NOT NULL, property_id BIGINT NOT NULL,
 tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL, verified_owner_id BIGINT NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, starts_at TIMESTAMP(3) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'REQUESTED', version BIGINT NOT NULL DEFAULT 0,
 property_snapshot_json JSON NOT NULL, source_json JSON NULL, arrival_reservation_id BIGINT NULL,
 payment_deadline TIMESTAMP(3) NULL, arrived_at TIMESTAMP(3) NULL,
 arrival_code_hash CHAR(64) NULL, code_expires_at TIMESTAMP(3) NULL,
 review_reason VARCHAR(1000) NOT NULL DEFAULT '', no_show_reported_at TIMESTAMP(3) NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 status_changed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 KEY idx_booking_property_change(owner_user_id,property_id,status_changed_at DESC,id DESC),
 UNIQUE KEY uk_booking_request(tenant_user_id,request_id), KEY idx_booking_tenant(tenant_user_id,id),
 KEY idx_booking_owner(owner_user_id,id), KEY idx_booking_due(status,payment_deadline),
 KEY idx_booking_attribution(tenant_user_id,unit_id,status,created_at,id),
 FOREIGN KEY(unit_id) REFERENCES rental_unit(id), FOREIGN KEY(property_id) REFERENCES rental_property(id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 FOREIGN KEY(verified_owner_id) REFERENCES verified_owner(id), FOREIGN KEY(arrival_reservation_id) REFERENCES wallet_reservation(id),
 CHECK(tenant_user_id<>owner_user_id), CHECK(status IN ('REQUESTED','ACCEPTED','PAID','ARRIVED','CANCELLED','EXPIRED','REVIEW','NO_SHOW')),
 CHECK(version>=0), CHECK(status<>'ACCEPTED' OR payment_deadline IS NOT NULL), CHECK(status<>'ARRIVED' OR arrived_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TRIGGER IF NOT EXISTS booking_status_time_insert BEFORE INSERT ON booking FOR EACH ROW
 SET NEW.status_changed_at = NEW.created_at;
CREATE TRIGGER IF NOT EXISTS booking_status_time_update BEFORE UPDATE ON booking FOR EACH ROW
 SET NEW.status_changed_at = IF(NEW.status <> OLD.status, CURRENT_TIMESTAMP(3), COALESCE(OLD.status_changed_at, NEW.status_changed_at));

CREATE TABLE IF NOT EXISTS booking_reschedule (
 booking_id BIGINT PRIMARY KEY,
 requested_starts_at TIMESTAMP(3) NOT NULL COMMENT '原始预约时间用于创建请求重放',
 proposed_by_user_id BIGINT NOT NULL,
 starts_at TIMESTAMP(3) NOT NULL,
 reason VARCHAR(500) NOT NULL,
 status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 CONSTRAINT fk_reschedule_booking FOREIGN KEY(booking_id) REFERENCES booking(id),
 CONSTRAINT fk_reschedule_proposer FOREIGN KEY(proposed_by_user_id) REFERENCES app_user(id),
 CONSTRAINT ck_reschedule_status CHECK(status IN ('PENDING','ACCEPTED','REJECTED','WITHDRAWN','INVALIDATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS booking_payment (
 booking_id BIGINT PRIMARY KEY, amount_fen BIGINT NOT NULL DEFAULT 5000, status VARCHAR(16) NOT NULL,
 paid_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), disposed_at TIMESTAMP(3) NULL,
 FOREIGN KEY(booking_id) REFERENCES booking(id), CHECK(amount_fen=5000),
 CHECK(status IN ('PAID','REFUNDED','RENT_CREDIT','COMPENSATED')),
 CHECK((status='PAID' AND disposed_at IS NULL) OR (status<>'PAID' AND disposed_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS deposit_transaction (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, booking_id BIGINT NOT NULL,
 kind ENUM('PAY','REFUND','RENT_CREDIT','COMPENSATE') CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 operation_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 amount_fen BIGINT NOT NULL DEFAULT 5000, reason VARCHAR(500) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_deposit_operation(operation_key), UNIQUE KEY uk_deposit_kind(booking_id,kind),
 UNIQUE KEY uk_deposit_transaction_kind(id,kind),
 FOREIGN KEY(booking_id) REFERENCES booking(id), CHECK(amount_fen=5000),
 CHECK(kind IN ('PAY','REFUND','RENT_CREDIT','COMPENSATE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS deposit_entry (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, transaction_id BIGINT NOT NULL,
 from_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 to_id VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 kind ENUM('PAY','REFUND','RENT_CREDIT','COMPENSATE') CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 amount_fen BIGINT NOT NULL DEFAULT 5000,
 UNIQUE KEY uk_deposit_entry_transaction(transaction_id),
 CONSTRAINT fk_deposit_entry_transaction_kind FOREIGN KEY(transaction_id,kind) REFERENCES deposit_transaction(id,kind),
 CONSTRAINT ck_deposit_entry_kind CHECK(kind IN ('PAY','REFUND','RENT_CREDIT','COMPENSATE')),
 CONSTRAINT ck_deposit_entry_amount CHECK(amount_fen=5000),
 CONSTRAINT ck_deposit_entry_direction CHECK(
   (kind='PAY' AND to_id='PLATFORM_ESCROW' AND REGEXP_LIKE(from_id,'^[1-9][0-9]{0,18}$','c'))
   OR (kind IN ('REFUND','RENT_CREDIT','COMPENSATE') AND from_id='PLATFORM_ESCROW' AND REGEXP_LIKE(to_id,'^[1-9][0-9]{0,18}$','c')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS attendance_window (
 tenant_user_id BIGINT NOT NULL, verified_owner_id BIGINT NOT NULL, window_started_at TIMESTAMP(3) NOT NULL,
 first_booking_id BIGINT NOT NULL, PRIMARY KEY(tenant_user_id,verified_owner_id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(verified_owner_id) REFERENCES verified_owner(id),
 FOREIGN KEY(first_booking_id) REFERENCES booking(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS lease_intent (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, booking_id BIGINT NOT NULL, unit_id BIGINT NOT NULL,
 tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL, source_json JSON NULL,
 deal_reservation_id BIGINT NULL, status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
 owner_confirmed BOOLEAN NOT NULL DEFAULT FALSE, tenant_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
 owner_evidence_json JSON NOT NULL, tenant_evidence_json JSON NOT NULL,
 deadline TIMESTAMP(3) NOT NULL, version BIGINT NOT NULL DEFAULT 0, review_reason VARCHAR(1000) NOT NULL DEFAULT '',
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 active_unit BIGINT GENERATED ALWAYS AS(CASE WHEN status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE') THEN unit_id ELSE NULL END) STORED,
 UNIQUE KEY uk_intent_active_unit(active_unit), KEY idx_intent_due(status,deadline),
 FOREIGN KEY(booking_id) REFERENCES booking(id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 FOREIGN KEY(deal_reservation_id) REFERENCES wallet_reservation(id),
 CHECK(status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE','REJECTED','EXPIRED','CANCELLED','ENDED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS reward_claim (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, booking_id BIGINT NOT NULL, intent_id BIGINT NULL,
 kind VARCHAR(24) NOT NULL, owner_user_id BIGINT NOT NULL, creator_user_id BIGINT NOT NULL,
 reservation_id BIGINT NOT NULL, gross_fen BIGINT NOT NULL, fee_fen BIGINT NOT NULL, net_fen BIGINT NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'WAITING', eligible_at TIMESTAMP(3) NOT NULL,
 reason VARCHAR(1000) NOT NULL DEFAULT '', settled_at TIMESTAMP(3) NULL,
 UNIQUE KEY uk_reward_reservation(reservation_id), UNIQUE KEY uk_reward_booking(booking_id,kind),
 FOREIGN KEY(booking_id) REFERENCES booking(id), FOREIGN KEY(intent_id) REFERENCES lease_intent(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(creator_user_id) REFERENCES app_user(id),
 FOREIGN KEY(reservation_id) REFERENCES wallet_reservation(id), KEY idx_reward_due(status,eligible_at),
 CHECK(kind IN ('ARRIVAL_REWARD','DEAL_REWARD')), CHECK(gross_fen>0 AND gross_fen=fee_fen+net_fen AND fee_fen>=0 AND net_fen>=0),
 CHECK(status IN ('WAITING','DISPUTED','SETTLED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS booking_outbox (
 booking_id BIGINT PRIMARY KEY, deliver_at TIMESTAMP(3) NOT NULL, sent BOOLEAN NOT NULL DEFAULT FALSE,
 attempts INT NOT NULL DEFAULT 0, sent_at TIMESTAMP(3) NULL,
 accept_notice_event_id BIGINT NULL, accept_notice_status VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
 UNIQUE KEY uk_booking_accept_event (accept_notice_event_id),
 KEY idx_booking_notice_pending (accept_notice_status, booking_id),
 KEY idx_booking_timeout_pending (sent, booking_id),
 CONSTRAINT fk_booking_accept_event FOREIGN KEY (accept_notice_event_id) REFERENCES operation_event(id),
 CONSTRAINT ck_booking_accept_notice CHECK (
   (accept_notice_event_id IS NULL AND accept_notice_status IS NULL)
   OR (accept_notice_event_id IS NOT NULL AND accept_notice_status IS NOT NULL
       AND CAST(accept_notice_status AS BINARY) IN ('PENDING','SENT'))),
 FOREIGN KEY(booking_id) REFERENCES booking(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 用户资料、通知、咨询与运营

CREATE TABLE IF NOT EXISTS user_profile (
 user_id BIGINT PRIMARY KEY,display_name VARCHAR(40) NOT NULL,bio VARCHAR(500) NOT NULL,
 avatar_file_id BIGINT NULL,email VARCHAR(254) NULL,contact VARCHAR(100) NULL,
 CONSTRAINT fk_user_profile_avatar FOREIGN KEY(avatar_file_id) REFERENCES file_object(id),
 updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS notification (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, event_id BIGINT NULL,
 title VARCHAR(200) NOT NULL, subject_type VARCHAR(32) NOT NULL, subject_id BIGINT NOT NULL,
 read_at TIMESTAMP(3) NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id), FOREIGN KEY(event_id) REFERENCES operation_event(id),
 UNIQUE KEY uk_notification_event(user_id,event_id), KEY idx_notification_user(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS conversation (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,
 user_low BIGINT NOT NULL, low_scope ENUM('PERSONAL','OWNER') NULL,
 user_high BIGINT NOT NULL, high_scope ENUM('PERSONAL','OWNER') NULL,
 legacy_only BOOLEAN NOT NULL DEFAULT FALSE,
 merged_into_id BIGINT NULL,
 CONSTRAINT fk_conversation_merge_target FOREIGN KEY(merged_into_id) REFERENCES conversation(id),
 CONSTRAINT chk_conversation_merge_source CHECK(merged_into_id IS NULL OR legacy_only=TRUE),
 UNIQUE KEY uk_conversation_scopes(user_low,low_scope,user_high,high_scope),
 KEY idx_conversation_high_scope(user_high,high_scope,id),
 FOREIGN KEY(user_low) REFERENCES app_user(id), FOREIGN KEY(user_high) REFERENCES app_user(id),
 CHECK(user_low<user_high),
 CONSTRAINT chk_chat_scopes CHECK((legacy_only=FALSE AND low_scope IS NOT NULL AND high_scope IS NOT NULL
     AND low_scope IN ('PERSONAL','OWNER') AND high_scope IN ('PERSONAL','OWNER'))
   OR (legacy_only=TRUE AND low_scope IS NULL AND high_scope IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS conversation_context (
 conversation_id BIGINT NOT NULL, context_type VARCHAR(16) NOT NULL, context_id BIGINT NOT NULL,
 PRIMARY KEY(conversation_id,context_type,context_id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id),
 CHECK(context_type IN ('PROPERTY','POST','COOPERATION') AND context_id>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS consultation_message (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, conversation_id BIGINT NOT NULL,sender_user_id BIGINT NOT NULL,
 body VARCHAR(1000) NOT NULL,request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 context_type VARCHAR(16) NULL, context_id BIGINT NULL,
 CONSTRAINT chk_message_source CHECK((context_type IS NULL AND context_id IS NULL)
   OR (context_type IS NOT NULL AND context_id IS NOT NULL)),
 FOREIGN KEY(conversation_id,context_type,context_id) REFERENCES conversation_context(conversation_id,context_type,context_id),
 UNIQUE KEY uk_message_request(sender_user_id,request_id), KEY idx_message_conversation(conversation_id,id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id), FOREIGN KEY(sender_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS post_favorite (
 user_id BIGINT NOT NULL,post_id BIGINT NOT NULL,created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,post_id), FOREIGN KEY(user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS support_case (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,reporter_user_id BIGINT NOT NULL,subject_type VARCHAR(16) NOT NULL,
 subject_id BIGINT NOT NULL,reason VARCHAR(1000) NOT NULL,evidence_json JSON NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'OPEN',resolution VARCHAR(1000) NOT NULL DEFAULT '',
 reviewer_user_id BIGINT NULL,version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),resolved_at TIMESTAMP(3) NULL,
 FOREIGN KEY(reporter_user_id) REFERENCES app_user(id), FOREIGN KEY(reviewer_user_id) REFERENCES app_user(id),
 KEY idx_case_queue(status,id), KEY idx_case_reporter(reporter_user_id,id),
 CHECK(subject_type IN ('POST','BOOKING','INTENT','REWARD')), CHECK(status IN ('OPEN','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS reward_reversal (
 reward_id BIGINT PRIMARY KEY,reviewer_user_id BIGINT NOT NULL,reason VARCHAR(1000) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(reward_id) REFERENCES reward_claim(id),FOREIGN KEY(reviewer_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 租赁合同与租金

CREATE TABLE IF NOT EXISTS lease_contract (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, intent_id BIGINT NOT NULL, unit_id BIGINT NOT NULL,
 owner_user_id BIGINT NOT NULL, tenant_user_id BIGINT NOT NULL,
 owner_username VARCHAR(32) NOT NULL, tenant_username VARCHAR(32) NOT NULL,
 monthly_rent_fen BIGINT NOT NULL, start_date DATE NOT NULL, end_date DATE NOT NULL,
 term_months INT NOT NULL, payment_cycle_months INT NOT NULL,
 body_text TEXT NOT NULL, body_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING_SIGNATURE', deadline TIMESTAMP(3) NOT NULL,
 owner_signed_at TIMESTAMP(3) NOT NULL, tenant_signed_at TIMESTAMP(3) NULL,
 tenant_signature VARCHAR(32) NULL, version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_contract_intent(intent_id), KEY idx_contract_tenant(tenant_user_id,id),
 KEY idx_contract_owner(owner_user_id,id), KEY idx_contract_end(status,end_date),
 FOREIGN KEY(intent_id) REFERENCES lease_intent(id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(tenant_user_id) REFERENCES app_user(id),
 CHECK(owner_user_id<>tenant_user_id), CHECK(monthly_rent_fen BETWEEN 1 AND 100000000),
 CHECK(term_months BETWEEN 1 AND 36), CHECK(payment_cycle_months IN (1,3,6,12)),
 CHECK(end_date>start_date), CHECK(version>=0),
 CHECK(status IN ('PENDING_SIGNATURE','SIGNED','ACTIVE','CANCELLED','EXPIRED','DISPUTED','ENDED')),
 CHECK((tenant_signed_at IS NULL AND tenant_signature IS NULL) OR (tenant_signed_at IS NOT NULL AND tenant_signature IS NOT NULL)),
 CHECK(status NOT IN ('SIGNED','ACTIVE','ENDED') OR tenant_signed_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rent_bill (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, contract_id BIGINT NOT NULL, period_no INT NOT NULL,
 period_start DATE NOT NULL, period_end DATE NOT NULL, due_at TIMESTAMP(3) NOT NULL,
 amount_fen BIGINT NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 paid_at TIMESTAMP(3) NULL, notified_at TIMESTAMP(3) NULL,
 UNIQUE KEY uk_rent_period(contract_id,period_no), KEY idx_rent_due(status,due_at,id),
 FOREIGN KEY(contract_id) REFERENCES lease_contract(id), CHECK(period_no BETWEEN 1 AND 36),
 CHECK(period_end>period_start), CHECK(amount_fen>0), CHECK(status IN ('PENDING','PAID','CANCELLED')),
 CHECK((status='PAID' AND paid_at IS NOT NULL) OR (status<>'PAID' AND paid_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS coupon_campaign (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, owner_user_id BIGINT NOT NULL, name VARCHAR(80) NOT NULL,
 threshold_fen BIGINT NOT NULL, discount_fen BIGINT NOT NULL, total INT NOT NULL, remaining INT NOT NULL,
 claim_start TIMESTAMP(3) NOT NULL, claim_end TIMESTAMP(3) NOT NULL, use_until TIMESTAMP(3) NOT NULL,
 status VARCHAR(12) NOT NULL DEFAULT 'DRAFT', version BIGINT NOT NULL DEFAULT 0, stopped_at TIMESTAMP(3) NULL,
 KEY idx_coupon_owner(owner_user_id,id), KEY idx_coupon_work(status,id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 CHECK(total>0 AND remaining BETWEEN 0 AND total), CHECK(threshold_fen>=0 AND discount_fen>0),
 CHECK(claim_start<claim_end AND claim_end<=use_until),
 CHECK(status IN ('DRAFT','PREPARING','OPEN','STOPPED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS coupon_claim (
 claim_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 campaign_id BIGINT NOT NULL, tenant_user_id BIGINT NOT NULL, campaign_version BIGINT NOT NULL,
 accepted_at TIMESTAMP(3) NOT NULL, status VARCHAR(12) NOT NULL, coupon_id BIGINT NULL,
 reason VARCHAR(160) NULL, return_stock BOOLEAN NOT NULL DEFAULT FALSE,
 KEY idx_claim_tenant(campaign_id,tenant_user_id), FOREIGN KEY(campaign_id) REFERENCES coupon_campaign(id),
 CHECK(status IN ('PROCESSING','SUCCESS','FAILED')),
 CHECK((status='SUCCESS')=(coupon_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_coupon (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, claim_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 campaign_id BIGINT NOT NULL, tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 name VARCHAR(80) NOT NULL, threshold_fen BIGINT NOT NULL, discount_fen BIGINT NOT NULL,
 use_until TIMESTAMP(3) NOT NULL, issued_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 used_at TIMESTAMP(3) NULL,
 UNIQUE KEY uk_coupon_claim(claim_id), UNIQUE KEY uk_coupon_per_tenant(campaign_id,tenant_user_id),
 KEY idx_coupon_wallet(tenant_user_id,owner_user_id,used_at,use_until),
 FOREIGN KEY(claim_id) REFERENCES coupon_claim(claim_id), FOREIGN KEY(campaign_id) REFERENCES coupon_campaign(id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 CHECK(discount_fen>0 AND threshold_fen>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS rent_payment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, bill_id BIGINT NOT NULL,
 tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 amount_fen BIGINT NOT NULL, credit_fen BIGINT NOT NULL DEFAULT 0, paid_fen BIGINT NOT NULL,
 deposit_transaction_id BIGINT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_rent_paid_bill(bill_id), UNIQUE KEY uk_rent_request(tenant_user_id,request_id),
 coupon_id BIGINT NULL, coupon_discount_fen BIGINT NOT NULL DEFAULT 0,
 UNIQUE KEY uk_rent_coupon(coupon_id), FOREIGN KEY(coupon_id) REFERENCES user_coupon(id),
 UNIQUE KEY uk_rent_deposit_credit(deposit_transaction_id),
 FOREIGN KEY(bill_id) REFERENCES rent_bill(id), FOREIGN KEY(tenant_user_id) REFERENCES app_user(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(deposit_transaction_id) REFERENCES deposit_transaction(id),
 CHECK(tenant_user_id<>owner_user_id),
 CONSTRAINT ck_rent_coupon_total CHECK(amount_fen>0 AND paid_fen>=0 AND amount_fen=paid_fen+credit_fen+coupon_discount_fen),
 CONSTRAINT ck_rent_coupon_amount CHECK((coupon_id IS NULL AND coupon_discount_fen=0) OR (coupon_id IS NOT NULL AND coupon_discount_fen>0)),
 CHECK((credit_fen=0 AND deposit_transaction_id IS NULL) OR (credit_fen=5000 AND deposit_transaction_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 房源帖子互动

CREATE TABLE IF NOT EXISTS property_stats_version (
    property_id BIGINT NOT NULL PRIMARY KEY,
    version BIGINT NOT NULL,
    FOREIGN KEY (property_id) REFERENCES rental_property(id),
    CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS property_post_like (
 property_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(property_id,user_id), KEY idx_property_like_user(user_id,property_id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS property_post_favorite (
 property_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(property_id,user_id), KEY idx_property_favorite_user(user_id,property_id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS property_post_comment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, property_id BIGINT NOT NULL, author_user_id BIGINT NOT NULL,
 body VARCHAR(1000) NOT NULL, request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 deleted BOOLEAN NOT NULL DEFAULT FALSE,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_property_comment_request(property_id,author_user_id,request_id),
 KEY idx_property_comment_list(property_id,deleted,id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(author_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 用户关注与互动通知

CREATE TABLE IF NOT EXISTS user_follow (
 follower_user_id BIGINT NOT NULL, followed_user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(follower_user_id,followed_user_id), KEY idx_followed(followed_user_id,follower_user_id),
 FOREIGN KEY(follower_user_id) REFERENCES app_user(id), FOREIGN KEY(followed_user_id) REFERENCES app_user(id),
 CHECK(follower_user_id<>followed_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS property_comment_reply (
 comment_id BIGINT PRIMARY KEY, reply_to_comment_id BIGINT NOT NULL,
 FOREIGN KEY(comment_id) REFERENCES property_post_comment(id),
 FOREIGN KEY(reply_to_comment_id) REFERENCES property_post_comment(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS social_notification (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, recipient_user_id BIGINT NOT NULL, actor_user_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, property_id BIGINT NULL, comment_id BIGINT NULL,
 read_at TIMESTAMP(3) NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 source_event_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
 UNIQUE KEY uk_social_notification_source(recipient_user_id,source_event_id),
 KEY idx_social_notification_inbox(recipient_user_id,kind,id),
 FOREIGN KEY(recipient_user_id) REFERENCES app_user(id), FOREIGN KEY(actor_user_id) REFERENCES app_user(id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(comment_id) REFERENCES property_post_comment(id),
 CHECK(kind IN ('COMMENT','LIKE','FAVORITE','FOLLOW')), CHECK(recipient_user_id<>actor_user_id),
 CHECK((kind='FOLLOW' AND property_id IS NULL AND comment_id IS NULL)
    OR (kind IN ('LIKE','FAVORITE') AND property_id IS NOT NULL AND comment_id IS NULL)
    OR (kind='COMMENT' AND property_id IS NOT NULL AND comment_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 社区评论、回复与评论点赞

CREATE TABLE IF NOT EXISTS community_post_comment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, post_id BIGINT NOT NULL, author_user_id BIGINT NOT NULL,
 body VARCHAR(1000) NOT NULL, request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reply_to_comment_id BIGINT NULL, deleted BOOLEAN NOT NULL DEFAULT FALSE,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_post_comment_request(post_id,author_user_id,request_id),
 KEY idx_post_comment_list(post_id,deleted,id),
 FOREIGN KEY(post_id) REFERENCES community_post(id), FOREIGN KEY(author_user_id) REFERENCES app_user(id),
 FOREIGN KEY(reply_to_comment_id) REFERENCES community_post_comment(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS community_comment_like (
 comment_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(comment_id,user_id), FOREIGN KEY(comment_id) REFERENCES community_post_comment(id),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS property_comment_like (
 comment_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(comment_id,user_id), FOREIGN KEY(comment_id) REFERENCES property_post_comment(id),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 帖子分享与社区点赞

CREATE TABLE IF NOT EXISTS message_post_share (
 message_id BIGINT PRIMARY KEY, post_id BIGINT NOT NULL,
 FOREIGN KEY(message_id) REFERENCES consultation_message(id),
 FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS post_share_request (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, sender_user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 note VARCHAR(1000) NOT NULL, recipients_json JSON NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_post_share_request(sender_user_id,request_id),
 FOREIGN KEY(sender_user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS post_share_recipient (
 request_id BIGINT NOT NULL, recipient_user_id BIGINT NOT NULL, conversation_id BIGINT NOT NULL,
 post_message_id BIGINT NOT NULL, note_message_id BIGINT NULL,
 PRIMARY KEY(request_id,conversation_id), UNIQUE KEY uk_share_post_message(post_message_id),
 FOREIGN KEY(request_id) REFERENCES post_share_request(id), FOREIGN KEY(recipient_user_id) REFERENCES app_user(id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id), FOREIGN KEY(post_message_id) REFERENCES consultation_message(id),
 FOREIGN KEY(note_message_id) REFERENCES consultation_message(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS community_post_like (
 post_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(post_id,user_id), FOREIGN KEY(post_id) REFERENCES community_post(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 流水与审计记录的只追加保护

CREATE TRIGGER IF NOT EXISTS wallet_entry_no_update BEFORE UPDATE ON wallet_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet entries are append only';

CREATE TRIGGER IF NOT EXISTS wallet_entry_no_delete BEFORE DELETE ON wallet_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet entries are append only';

CREATE TRIGGER IF NOT EXISTS wallet_transaction_no_update BEFORE UPDATE ON wallet_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet transactions are append only';

CREATE TRIGGER IF NOT EXISTS wallet_transaction_no_delete BEFORE DELETE ON wallet_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet transactions are append only';

CREATE TRIGGER IF NOT EXISTS deposit_transaction_no_update BEFORE UPDATE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';

CREATE TRIGGER IF NOT EXISTS deposit_transaction_no_delete BEFORE DELETE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';

CREATE TRIGGER IF NOT EXISTS deposit_entry_no_update BEFORE UPDATE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';

CREATE TRIGGER IF NOT EXISTS deposit_entry_no_delete BEFORE DELETE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_update BEFORE UPDATE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_delete BEFORE DELETE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS rent_payment_no_update BEFORE UPDATE ON rent_payment FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rent payments are append only';

CREATE TRIGGER IF NOT EXISTS rent_payment_no_delete BEFORE DELETE ON rent_payment FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rent payments are append only';

CREATE TABLE IF NOT EXISTS owner_housing_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    applicant_user_id BIGINT NOT NULL,
    identity_application_id BIGINT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legal_name VARCHAR(80) NOT NULL,
    certificate_file_ids_json JSON NOT NULL,
    certificate_number VARCHAR(160) NOT NULL,
    property_location VARCHAR(200) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    reviewer_user_id BIGINT NULL,
    review_reason VARCHAR(500) NULL,
    reviewed_at TIMESTAMP(3) NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    rental_property_id BIGINT NULL,
    UNIQUE KEY uk_housing_identity (identity_application_id),
    UNIQUE KEY uk_housing_request (applicant_user_id,request_id),
    UNIQUE KEY uk_housing_listing (rental_property_id),
    KEY idx_housing_review (status,id),
    KEY idx_housing_certificate (applicant_user_id,certificate_number),
    FOREIGN KEY (applicant_user_id) REFERENCES app_user(id),
    FOREIGN KEY (identity_application_id) REFERENCES owner_application(id),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    FOREIGN KEY (rental_property_id) REFERENCES rental_property(id),
    CHECK (JSON_TYPE(certificate_file_ids_json)='ARRAY' AND JSON_LENGTH(certificate_file_ids_json) BETWEEN 1 AND 10),
    CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    CHECK ((status='PENDING' AND reviewer_user_id IS NULL AND reviewed_at IS NULL)
        OR (status<>'PENDING' AND reviewer_user_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (rental_property_id IS NULL OR status='APPROVED')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 房源创建事务写入事件。发送确认与布隆消费确认相互独立，重复投递沿用同一事件 ID。
CREATE TABLE IF NOT EXISTS domain_event_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(64) CHARACTER SET ascii NOT NULL,
    schema_version SMALLINT NOT NULL,
    aggregate_type VARCHAR(40) CHARACTER SET ascii NOT NULL,
    aggregate_id BIGINT NOT NULL,
    aggregate_version BIGINT NULL,
    occurred_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    payload_json JSON NOT NULL,
    status VARCHAR(12) CHARACTER SET ascii NOT NULL DEFAULT 'PENDING',
    sent_at TIMESTAMP(3) NULL,
    UNIQUE KEY uk_domain_event_id (event_id),
    KEY idx_domain_outbox_pending (event_type,status,id),
    CHECK ((status='PENDING' AND sent_at IS NULL) OR (status='SENT' AND sent_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
