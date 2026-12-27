SET NAMES utf8mb4;

SET SESSION innodb_ft_enable_stopword=OFF;

CREATE TABLE IF NOT EXISTS `wallet_account` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_code` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `owner_user_id` bigint DEFAULT NULL,
  `account_type` varchar(24) NOT NULL,
  `currency` char(3) NOT NULL DEFAULT 'CNY',
  `available_fen` bigint NOT NULL DEFAULT '0',
  `frozen_fen` bigint NOT NULL DEFAULT '0',
  `version` bigint NOT NULL DEFAULT '0',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wallet_code` (`account_code`),
  UNIQUE KEY `uk_wallet_user` (`owner_user_id`),
  CONSTRAINT `ck_wallet_balances` CHECK ((((`account_type` = _utf8mb4'USER') and (`available_fen` >= 0) and (`frozen_fen` >= 0) and ((`available_fen` + `frozen_fen`) <= 1000000000000)) or ((`account_type` = _utf8mb4'SIMULATION_CLEARING') and (`frozen_fen` = 0)) or ((`account_type` = _utf8mb4'PLATFORM_FEE') and (`available_fen` >= 0) and (`frozen_fen` = 0)))),
  CONSTRAINT `ck_wallet_currency` CHECK ((`currency` = _utf8mb4'CNY')),
  CONSTRAINT `ck_wallet_type` CHECK ((((`account_type` = _utf8mb4'USER') and (`owner_user_id` is not null) and (`account_code` = concat(_utf8mb4'USER:',`owner_user_id`))) or ((`account_type` = _utf8mb4'SIMULATION_CLEARING') and (`owner_user_id` is null) and (`account_code` = _utf8mb4'SYSTEM:SIMULATION_CLEARING')) or ((`account_type` = _utf8mb4'PLATFORM_FEE') and (`owner_user_id` is null) and (`account_code` = _utf8mb4'SYSTEM:PLATFORM_FEE')))),
  CONSTRAINT `ck_wallet_version` CHECK ((`version` >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `wallet_transaction` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `operation_key` varchar(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `request_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `account_id` bigint NOT NULL,
  `kind` varchar(24) NOT NULL,
  `business_type` varchar(32) NOT NULL,
  `business_key` varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `amount_fen` bigint NOT NULL,
  `available_after` bigint NOT NULL,
  `frozen_after` bigint NOT NULL,
  `note` varchar(200) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wallet_operation` (`operation_key`),
  KEY `idx_wallet_transaction_account` (`account_id`,`id`),
  CONSTRAINT `fk_wallet_transaction_account` FOREIGN KEY (`account_id`) REFERENCES `wallet_account` (`id`),
  CONSTRAINT `ck_wallet_transaction_amount` CHECK (((`amount_fen` > 0) and (`amount_fen` <= 1000000000000))),
  CONSTRAINT `ck_wallet_transaction_balance` CHECK (((`available_after` >= 0) and (`frozen_after` >= 0) and ((`available_after` + `frozen_after`) <= 1000000000000))),
  CONSTRAINT `ck_wallet_transaction_kind` CHECK ((`kind` in (_utf8mb4'SIMULATED_TOP_UP',_utf8mb4'RESERVE',_utf8mb4'RELEASE',_utf8mb4'REWARD_NET',_utf8mb4'REWARD_FEE',_utf8mb4'REVERSAL')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `wallet_entry` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `transaction_id` bigint NOT NULL,
  `account_id` bigint NOT NULL,
  `entry_number` int NOT NULL,
  `bucket` varchar(16) NOT NULL,
  `delta_fen` bigint NOT NULL,
  `balance_after` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wallet_entry_number` (`transaction_id`,`entry_number`),
  UNIQUE KEY `uk_wallet_entry_bucket` (`transaction_id`,`account_id`,`bucket`),
  KEY `idx_wallet_entry_account` (`account_id`,`bucket`,`id`),
  CONSTRAINT `fk_wallet_entry_account` FOREIGN KEY (`account_id`) REFERENCES `wallet_account` (`id`),
  CONSTRAINT `fk_wallet_entry_transaction` FOREIGN KEY (`transaction_id`) REFERENCES `wallet_transaction` (`id`),
  CONSTRAINT `ck_wallet_entry_bucket` CHECK ((`bucket` in (_utf8mb4'AVAILABLE',_utf8mb4'FROZEN'))),
  CONSTRAINT `ck_wallet_entry_delta` CHECK ((`delta_fen` <> 0)),
  CONSTRAINT `ck_wallet_entry_number` CHECK ((`entry_number` in (1,2)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `wallet_reservation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `account_id` bigint NOT NULL,
  `purpose` varchar(24) NOT NULL,
  `business_key` varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `amount_fen` bigint NOT NULL,
  `status` varchar(16) NOT NULL,
  `reserve_transaction_id` bigint NOT NULL,
  `release_transaction_id` bigint DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `released_at` timestamp(3) NULL DEFAULT NULL,
  `settlement_key` varchar(96) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_wallet_business_reserve` (`account_id`,`purpose`,`business_key`),
  UNIQUE KEY `uk_wallet_reserve_transaction` (`reserve_transaction_id`),
  UNIQUE KEY `uk_wallet_release_transaction` (`release_transaction_id`),
  KEY `idx_wallet_reservation_account` (`account_id`,`id`),
  CONSTRAINT `fk_wallet_release_transaction` FOREIGN KEY (`release_transaction_id`) REFERENCES `wallet_transaction` (`id`),
  CONSTRAINT `fk_wallet_reservation_account` FOREIGN KEY (`account_id`) REFERENCES `wallet_account` (`id`),
  CONSTRAINT `fk_wallet_reserve_transaction` FOREIGN KEY (`reserve_transaction_id`) REFERENCES `wallet_transaction` (`id`),
  CONSTRAINT `ck_wallet_reservation_amount` CHECK (((`amount_fen` > 0) and (`amount_fen` <= 1000000000000))),
  CONSTRAINT `ck_wallet_reservation_purpose` CHECK ((`purpose` in (_utf8mb4'ARRIVAL_REWARD',_utf8mb4'DEAL_REWARD'))),
  CONSTRAINT `ck_wallet_reservation_state` CHECK ((((`status` = _utf8mb4'RESERVED') and (`release_transaction_id` is null) and (`released_at` is null) and (`settlement_key` is null)) or ((`status` = _utf8mb4'RELEASED') and (`release_transaction_id` is not null) and (`released_at` is not null) and (`settlement_key` is null)) or ((`status` = _utf8mb4'SETTLED') and (`release_transaction_id` is null) and (`released_at` is not null) and (`settlement_key` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `operation_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `actor_user_id` bigint DEFAULT NULL,
  `actor_kind` varchar(16) NOT NULL,
  `subject_type` varchar(32) NOT NULL,
  `subject_id` bigint NOT NULL,
  `action` varchar(40) NOT NULL,
  `detail` varchar(1000) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `actor_user_id` (`actor_user_id`),
  KEY `idx_event_subject` (`subject_type`,`subject_id`,`id`),
  CONSTRAINT `operation_event_chk_1` CHECK ((((`actor_kind` = _utf8mb4'USER') and (`actor_user_id` is not null)) or ((`actor_kind` = _utf8mb4'SYSTEM') and (`actor_user_id` is null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `domain_event_outbox` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `event_id` varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `event_type` varchar(64) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  `schema_version` smallint NOT NULL,
  `aggregate_type` varchar(40) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  `aggregate_id` bigint NOT NULL,
  `aggregate_version` bigint DEFAULT NULL,
  `occurred_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `payload_json` json NOT NULL,
  `status` varchar(12) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL DEFAULT 'PENDING',
  `sent_at` timestamp(3) NULL DEFAULT NULL,
  `delivery_channel` varchar(16) CHARACTER SET ascii COLLATE ascii_general_ci DEFAULT NULL,
  `deliver_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_domain_event_id` (`event_id`),
  KEY `idx_domain_outbox_pending` (`event_type`,`status`,`id`),
  KEY `idx_domain_due` (`status`,`delivery_channel`,`deliver_at`,`id`),
  CONSTRAINT `domain_event_outbox_chk_1` CHECK ((((`status` = _ascii'PENDING') and (`sent_at` is null)) or ((`status` = _ascii'SENT') and (`sent_at` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
