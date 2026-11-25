-- 环境：MySQL 8.4 / enjoy_rent；编写日期：2026-11-14。
-- 显式执行并核验；不由应用自动迁移。资金以整数分保存，本模块仅处理模拟推广资金。
SET SESSION time_zone = '+00:00';

CREATE TABLE wallet_account (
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
        OR (account_type='SIMULATION_CLEARING' AND owner_user_id IS NULL AND account_code='SYSTEM:SIMULATION_CLEARING')),
    CONSTRAINT ck_wallet_currency CHECK (currency='CNY'),
    CONSTRAINT ck_wallet_version CHECK (version>=0),
    CONSTRAINT ck_wallet_balances CHECK ((account_type='USER' AND available_fen>=0 AND frozen_fen>=0
        AND available_fen<=1000000000000 AND frozen_fen<=1000000000000
        AND available_fen+frozen_fen<=1000000000000)
        OR (account_type='SIMULATION_CLEARING' AND frozen_fen=0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE wallet_transaction (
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
    CONSTRAINT ck_wallet_transaction_kind CHECK (kind IN ('SIMULATED_TOP_UP','RESERVE','RELEASE')),
    CONSTRAINT ck_wallet_transaction_amount CHECK (amount_fen>0 AND amount_fen<=1000000000000),
    CONSTRAINT ck_wallet_transaction_balance CHECK (available_after>=0 AND frozen_after>=0
        AND available_after+frozen_after<=1000000000000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE wallet_entry (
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

CREATE TABLE wallet_reservation (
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
    UNIQUE KEY uk_wallet_business_reserve (account_id,purpose,business_key),
    UNIQUE KEY uk_wallet_reserve_transaction (reserve_transaction_id),
    UNIQUE KEY uk_wallet_release_transaction (release_transaction_id),
    KEY idx_wallet_reservation_account (account_id,id),
    CONSTRAINT fk_wallet_reservation_account FOREIGN KEY (account_id) REFERENCES wallet_account(id),
    CONSTRAINT fk_wallet_reserve_transaction FOREIGN KEY (reserve_transaction_id) REFERENCES wallet_transaction(id),
    CONSTRAINT fk_wallet_release_transaction FOREIGN KEY (release_transaction_id) REFERENCES wallet_transaction(id),
    CONSTRAINT ck_wallet_reservation_purpose CHECK (purpose IN ('ARRIVAL_REWARD','DEAL_REWARD')),
    CONSTRAINT ck_wallet_reservation_amount CHECK (amount_fen>0 AND amount_fen<=1000000000000),
    CONSTRAINT ck_wallet_reservation_state CHECK ((status='RESERVED' AND release_transaction_id IS NULL AND released_at IS NULL)
        OR (status='RELEASED' AND release_transaction_id IS NOT NULL AND released_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO wallet_account(account_code,account_type) VALUES('SYSTEM:SIMULATION_CLEARING','SIMULATION_CLEARING');

-- 仅追加：应用账号直接执行UPDATE/DELETE也不能改写已提交流水；修正必须新增独立业务流水。
CREATE TRIGGER wallet_entry_no_update BEFORE UPDATE ON wallet_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet entries are append only';
CREATE TRIGGER wallet_entry_no_delete BEFORE DELETE ON wallet_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet entries are append only';
CREATE TRIGGER wallet_transaction_no_update BEFORE UPDATE ON wallet_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet transactions are append only';
CREATE TRIGGER wallet_transaction_no_delete BEFORE DELETE ON wallet_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet transactions are append only';
