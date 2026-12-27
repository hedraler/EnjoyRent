CREATE TABLE IF NOT EXISTS trade_party (
    id bigint PRIMARY KEY,
    username varchar(100) NOT NULL,
    display_name varchar(100),
    enabled boolean NOT NULL,
    revision bigint NOT NULL
);
CREATE TABLE IF NOT EXISTS trade_owner (
    user_id bigint PRIMARY KEY,
    verified_owner_id bigint NOT NULL,
    INDEX (verified_owner_id)
);
-- 锁定本域聚合的行。无跨库外键，房源可租状态只取房源服务裁决。
CREATE TABLE IF NOT EXISTS trade_guard (
    kind varchar(16) CHARACTER SET ascii NOT NULL,
    subject bigint NOT NULL,
    PRIMARY KEY(kind,subject)
);
CREATE TABLE IF NOT EXISTS trade_attempt (
    operation_id varchar(80) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    scope_key varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state enum('PREPARE','CONFIRM','ABORT','DONE','VOID') NOT NULL,
    active_scope varchar(128) CHARACTER SET ascii COLLATE ascii_bin GENERATED ALWAYS AS
      (IF(state IN ('PREPARE','CONFIRM','ABORT'),scope_key,NULL)) STORED,
    selection JSON NOT NULL,
    funds JSON,
    target_kind varchar(24),
    target_id bigint,
    next_at timestamp(3) NOT NULL,
    failures int NOT NULL DEFAULT 0,
    created_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    changed_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    UNIQUE KEY one_preparation(active_scope),
    INDEX ix_recover(state,next_at),
    INDEX ix_target(target_kind,target_id)
);
CREATE TABLE IF NOT EXISTS inventory_link (
    operation_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    kind varchar(16) NOT NULL,
    subject bigint NOT NULL,
    unit_id bigint NOT NULL,
    wanted enum('ACTIVE','RELEASED') NOT NULL,
    expires_at timestamp(3) NULL,
    revision bigint NOT NULL DEFAULT 1,
    applied bigint NOT NULL DEFAULT 0,
    retry_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX ix_subject(kind,subject),
    INDEX ix_due(retry_at)
);
INSERT INTO inventory_link(operation_id,kind,subject,unit_id,wanted,expires_at,applied)
SELECT CONCAT('legacy:booking:',id),'BOOK',id,unit_id,'ACTIVE',IF(status='ARRIVED',arrived_at+INTERVAL 7 DAY,NULL),1
FROM booking WHERE status IN ('REQUESTED','ACCEPTED','PAID','REVIEW','ARRIVED')
ON DUPLICATE KEY UPDATE operation_id=operation_id;
INSERT INTO inventory_link(operation_id,kind,subject,unit_id,wanted,applied)
SELECT CONCAT('legacy:lease_intent:',id),IF(status='ACTIVE','LEASE','INTENT'),id,unit_id,'ACTIVE',1
FROM lease_intent WHERE status IN ('DRAFT','REVIEW','DISPUTED','ACTIVE')
ON DUPLICATE KEY UPDATE operation_id=operation_id;
CREATE TABLE IF NOT EXISTS funds_job (
    operation_id varchar(80) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    command_json JSON NOT NULL,
    reward_id bigint,
    reviewer_id bigint,
    reason varchar(1000),
    state enum('PENDING','DONE','REVIEW') NOT NULL DEFAULT 'PENDING',
    tries int NOT NULL DEFAULT 0,
    next_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    changed_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    INDEX ix_funds(state,next_at), INDEX ix_reward(reward_id,state)
);
CREATE TABLE IF NOT EXISTS notice_seen (
    audit_id bigint NOT NULL,
    recipient bigint NOT NULL,
    notice_id bigint NOT NULL,
    visible_at timestamp(3) NOT NULL,
    PRIMARY KEY(audit_id,recipient)
);
