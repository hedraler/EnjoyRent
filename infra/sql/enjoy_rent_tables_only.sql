-- 享租客空库建表脚本 · MySQL 8.4
-- 在客户端选中目标数据库，以 utf8mb4 连接执行。
-- 帖子全文索引使用 ngram_token_size=2。建索引的连接使用 innodb_ft_enable_stopword=OFF。

-- 业务维护

CREATE TABLE IF NOT EXISTS `maintenance_gate` (
  `resource_name` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`resource_name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 账号与角色

CREATE TABLE IF NOT EXISTS `app_user` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '用户ID',
  `username` varchar(32) NOT NULL COMMENT '用户名，大小写不敏感',
  `password_hash` varchar(100) NOT NULL COMMENT 'BCrypt密码哈希',
  `enabled` tinyint(1) NOT NULL DEFAULT '1' COMMENT '账号是否启用',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `updated_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_app_user_username` (`username`),
  CONSTRAINT `ck_app_user_enabled` CHECK ((`enabled` in (0,1)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户账号';

CREATE TABLE IF NOT EXISTS `user_role` (
  `user_id` bigint NOT NULL COMMENT '用户ID',
  `role` varchar(20) NOT NULL COMMENT '角色编码',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '角色授予时间',
  PRIMARY KEY (`user_id`,`role`),
  CONSTRAINT `fk_user_role_user` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `ck_user_role_role` CHECK ((`role` in (_utf8mb4'TENANT',_utf8mb4'OWNER',_utf8mb4'CREATOR',_utf8mb4'ADMIN')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='用户角色';

-- 文件

CREATE TABLE IF NOT EXISTS `file_object` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '文件ID',
  `uploader_user_id` bigint NOT NULL COMMENT '上传用户ID，由登录身份确定',
  `storage_key` varchar(255) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '后端生成的存储键，不使用用户文件名作为路径',
  `original_filename` varchar(255) NOT NULL COMMENT '原始文件名，仅用于展示',
  `media_type` varchar(100) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '后端校验后的文件媒体类型',
  `size_bytes` bigint NOT NULL COMMENT '文件大小，单位字节',
  `sha256` char(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '后端计算的文件内容哈希',
  `visibility` varchar(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PRIVATE' COMMENT '访问分类：PUBLIC、PRIVATE',
  `purpose` varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '文件用途',
  `status` varchar(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING、READY、FAILED、DELETED',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
  `updated_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_object_storage_key` (`storage_key`),
  KEY `idx_file_object_uploader_purpose` (`uploader_user_id`,`purpose`,`created_at`,`id`),
  CONSTRAINT `fk_file_object_uploader` FOREIGN KEY (`uploader_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `ck_file_object_access` CHECK ((((`purpose` = _utf8mb4'PUBLIC_IMAGE') and (`visibility` = _utf8mb4'PUBLIC')) or ((`purpose` in (_utf8mb4'OWNER_IDENTITY',_utf8mb4'PROPERTY_OWNERSHIP',_utf8mb4'LEASE_EVIDENCE')) and (`visibility` = _utf8mb4'PRIVATE')))),
  CONSTRAINT `ck_file_object_purpose` CHECK ((`purpose` in (_utf8mb4'OWNER_IDENTITY',_utf8mb4'PROPERTY_OWNERSHIP',_utf8mb4'LEASE_EVIDENCE',_utf8mb4'PUBLIC_IMAGE'))),
  CONSTRAINT `ck_file_object_ready` CHECK (((`status` <> _utf8mb4'READY') or (`sha256` is not null))),
  CONSTRAINT `ck_file_object_size` CHECK ((`size_bytes` > 0)),
  CONSTRAINT `ck_file_object_status` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'READY',_utf8mb4'FAILED',_utf8mb4'DELETED'))),
  CONSTRAINT `ck_file_object_visibility` CHECK ((`visibility` in (_utf8mb4'PUBLIC',_utf8mb4'PRIVATE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='文件元数据';

-- 产权认证与房源

CREATE TABLE IF NOT EXISTS `verified_owner` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `identity_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `legal_name` varchar(80) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_verified_identity` (`identity_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `owner_profile` (
  `user_id` bigint NOT NULL,
  `verified_owner_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`),
  KEY `verified_owner_id` (`verified_owner_id`),
  CONSTRAINT `owner_profile_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `owner_profile_ibfk_2` FOREIGN KEY (`verified_owner_id`) REFERENCES `verified_owner` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `owner_application` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `applicant_user_id` bigint NOT NULL,
  `legal_name` varchar(80) NOT NULL,
  `identity_file_ids_json` json NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `review_reason` varchar(500) DEFAULT NULL,
  `reviewer_user_id` bigint DEFAULT NULL,
  `verified_owner_id` bigint DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `reviewed_at` timestamp(3) NULL DEFAULT NULL,
  `pending_user_id` bigint GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'PENDING') then `applicant_user_id` else NULL end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_owner_pending` (`pending_user_id`),
  KEY `idx_owner_applicant` (`applicant_user_id`,`id`),
  KEY `idx_owner_review_queue` (`status`,`id`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  KEY `verified_owner_id` (`verified_owner_id`),
  CONSTRAINT `owner_application_ibfk_1` FOREIGN KEY (`applicant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `owner_application_ibfk_2` FOREIGN KEY (`reviewer_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `owner_application_ibfk_3` FOREIGN KEY (`verified_owner_id`) REFERENCES `verified_owner` (`id`),
  CONSTRAINT `owner_application_chk_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED'))),
  CONSTRAINT `owner_application_chk_2` CHECK ((json_length(`identity_file_ids_json`) between 1 and 3)),
  CONSTRAINT `owner_application_chk_3` CHECK ((((`status` = _utf8mb4'PENDING') and (`reviewer_user_id` is null) and (`reviewed_at` is null)) or ((`status` <> _utf8mb4'PENDING') and (`reviewer_user_id` is not null) and (`reviewed_at` is not null)))),
  CONSTRAINT `owner_application_chk_4` CHECK (((`status` <> _utf8mb4'APPROVED') or (`verified_owner_id` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `review_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `subject_type` varchar(16) NOT NULL,
  `subject_id` bigint NOT NULL,
  `revision_number` int NOT NULL,
  `reviewer_user_id` bigint NOT NULL,
  `decision` varchar(16) NOT NULL,
  `reason` varchar(500) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_review_once` (`subject_type`,`subject_id`,`revision_number`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  CONSTRAINT `review_event_ibfk_1` FOREIGN KEY (`reviewer_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `review_event_chk_1` CHECK ((`subject_type` in (_utf8mb4'OWNER',_utf8mb4'PROPERTY'))),
  CONSTRAINT `review_event_chk_2` CHECK ((`decision` in (_utf8mb4'APPROVED',_utf8mb4'REJECTED'))),
  CONSTRAINT `review_event_chk_3` CHECK ((`revision_number` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `rental_property` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `owner_user_id` bigint NOT NULL,
  `verified_owner_id` bigint NOT NULL,
  `rental_mode` varchar(16) NOT NULL,
  `address_key` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'DRAFT',
  `published` tinyint(1) NOT NULL DEFAULT '0',
  `version` bigint NOT NULL DEFAULT '0',
  `revision_number` int NOT NULL DEFAULT '1',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `updated_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_owner_property_address` (`verified_owner_id`,`address_key`),
  KEY `idx_property_owner` (`owner_user_id`,`id`),
  KEY `idx_property_public` (`published`,`status`,`id`),
  CONSTRAINT `rental_property_ibfk_1` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `rental_property_ibfk_2` FOREIGN KEY (`verified_owner_id`) REFERENCES `verified_owner` (`id`),
  CONSTRAINT `rental_property_chk_1` CHECK ((`rental_mode` in (_utf8mb4'WHOLE',_utf8mb4'ROOM'))),
  CONSTRAINT `rental_property_chk_2` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED'))),
  CONSTRAINT `rental_property_chk_3` CHECK ((`published` in (0,1))),
  CONSTRAINT `rental_property_chk_4` CHECK (((`published` = false) or (`status` = _utf8mb4'APPROVED'))),
  CONSTRAINT `rental_property_chk_5` CHECK (((`version` >= 0) and (`revision_number` > 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `rental_unit` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `property_id` bigint NOT NULL,
  `unit_code` varchar(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_property_unit` (`property_id`,`unit_code`),
  CONSTRAINT `rental_unit_ibfk_1` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_revision` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `property_id` bigint NOT NULL,
  `revision_number` int NOT NULL,
  `snapshot_json` json NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_property_revision` (`property_id`,`revision_number`),
  CONSTRAINT `property_revision_ibfk_1` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `property_revision_chk_1` CHECK ((`revision_number` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 钱包与账本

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
  CONSTRAINT `fk_wallet_user` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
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

-- 推广合作与社区帖子

CREATE TABLE IF NOT EXISTS `creator_profile` (
  `user_id` bigint NOT NULL,
  `display_name` varchar(40) NOT NULL,
  `bio` varchar(500) NOT NULL,
  `rules_version` varchar(24) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`),
  CONSTRAINT `creator_profile_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `cooperation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `unit_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `creator_user_id` bigint NOT NULL,
  `arrival_fen` bigint NOT NULL,
  `deal_fen` bigint NOT NULL,
  `fee_per_mille` int NOT NULL DEFAULT '6',
  `rules_version` varchar(24) NOT NULL,
  `expires_at` timestamp(3) NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `version` bigint NOT NULL DEFAULT '0',
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `reason` varchar(500) NOT NULL DEFAULT '',
  `accepted_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `active_creator` bigint GENERATED ALWAYS AS ((case when (`status` in (_utf8mb4'PENDING',_utf8mb4'ACTIVE')) then `creator_user_id` else NULL end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_cooperation_request` (`creator_user_id`,`request_id`),
  UNIQUE KEY `uk_cooperation_open` (`unit_id`,`active_creator`),
  KEY `idx_cooperation_owner` (`owner_user_id`,`id`),
  KEY `idx_cooperation_expiry` (`status`,`expires_at`,`id`),
  CONSTRAINT `cooperation_ibfk_1` FOREIGN KEY (`unit_id`) REFERENCES `rental_unit` (`id`),
  CONSTRAINT `cooperation_ibfk_2` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `cooperation_ibfk_3` FOREIGN KEY (`creator_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `cooperation_chk_1` CHECK ((`owner_user_id` <> `creator_user_id`)),
  CONSTRAINT `cooperation_chk_2` CHECK (((`arrival_fen` between 0 and 100000000) and (`deal_fen` between 0 and 100000000))),
  CONSTRAINT `cooperation_chk_3` CHECK (((`arrival_fen` + `deal_fen`) > 0)),
  CONSTRAINT `cooperation_chk_4` CHECK ((`fee_per_mille` = 6)),
  CONSTRAINT `cooperation_chk_5` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'ACTIVE',_utf8mb4'REJECTED',_utf8mb4'REVOKED',_utf8mb4'EXPIRED'))),
  CONSTRAINT `cooperation_chk_6` CHECK ((`version` >= 0)),
  CONSTRAINT `cooperation_chk_7` CHECK (((`status` <> _utf8mb4'ACTIVE') or (`accepted_at` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `community_post` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `author_user_id` bigint NOT NULL,
  `title` varchar(100) NOT NULL,
  `body` text NOT NULL,
  `photo_ids_json` json NOT NULL,
  `cooperation_id` bigint DEFAULT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PUBLIC',
  `version` bigint NOT NULL DEFAULT '0',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `rank_version` bigint NOT NULL DEFAULT '1',
  PRIMARY KEY (`id`),
  KEY `cooperation_id` (`cooperation_id`),
  KEY `idx_post_public` (`status`,`id`),
  KEY `idx_post_author` (`author_user_id`,`id`),
  FULLTEXT KEY `ft_home_post_text` (`title`,`body`) WITH PARSER `ngram` ,
  CONSTRAINT `community_post_ibfk_1` FOREIGN KEY (`author_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `community_post_ibfk_2` FOREIGN KEY (`cooperation_id`) REFERENCES `cooperation` (`id`),
  CONSTRAINT `community_post_chk_1` CHECK ((`status` in (_utf8mb4'PUBLIC',_utf8mb4'HIDDEN'))),
  CONSTRAINT `community_post_chk_2` CHECK ((json_length(`photo_ids_json`) <= 9))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `creator_application` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `applicant_user_id` bigint NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `display_name` varchar(40) NOT NULL,
  `bio` varchar(500) NOT NULL DEFAULT '',
  `sample_type` varchar(8) NOT NULL,
  `post_id` bigint DEFAULT NULL,
  `sample_title` varchar(100) NOT NULL,
  `sample_body` text NOT NULL,
  `photo_ids_json` json NOT NULL,
  `draft_title` varchar(100) NOT NULL DEFAULT '',
  `draft_body` text NOT NULL,
  `agree_rules` tinyint(1) NOT NULL,
  `rules_version` varchar(24) NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `reviewer_user_id` bigint DEFAULT NULL,
  `review_reason` varchar(500) DEFAULT NULL,
  `reviewed_at` timestamp(3) NULL DEFAULT NULL,
  `pending_applicant` bigint GENERATED ALWAYS AS ((case when (`status` = _utf8mb4'PENDING') then `applicant_user_id` end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_creator_application_request` (`applicant_user_id`,`request_id`),
  UNIQUE KEY `uk_creator_application_pending` (`pending_applicant`),
  KEY `idx_creator_application_applicant` (`applicant_user_id`,`id`),
  KEY `idx_creator_application_status` (`status`,`id`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `creator_application_ibfk_1` FOREIGN KEY (`applicant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `creator_application_ibfk_2` FOREIGN KEY (`reviewer_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `creator_application_ibfk_3` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`),
  CONSTRAINT `creator_application_chk_1` CHECK ((`agree_rules` = true)),
  CONSTRAINT `creator_application_chk_2` CHECK ((((`sample_type` = _utf8mb4'DRAFT') and (`post_id` is null)) or ((`sample_type` = _utf8mb4'POST') and (`post_id` is not null)))),
  CONSTRAINT `creator_application_chk_3` CHECK (((json_type(`photo_ids_json`) = _utf8mb4'ARRAY') and (json_length(`photo_ids_json`) <= 9))),
  CONSTRAINT `creator_application_chk_4` CHECK ((((`status` = _utf8mb4'PENDING') and (`reviewer_user_id` is null) and (`reviewed_at` is null)) or ((`status` in (_utf8mb4'APPROVED',_utf8mb4'REJECTED')) and (`reviewer_user_id` is not null) and (`reviewed_at` is not null)))),
  CONSTRAINT `creator_application_chk_5` CHECK (((`status` <> _utf8mb4'REJECTED') or ((`review_reason` is not null) and (char_length(trim(`review_reason`)) > 0))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `promotion_touch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `tenant_user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `cooperation_id` bigint NOT NULL,
  `unit_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  KEY `post_id` (`post_id`),
  KEY `cooperation_id` (`cooperation_id`),
  KEY `unit_id` (`unit_id`),
  KEY `idx_touch_source` (`tenant_user_id`,`unit_id`,`created_at`,`id`),
  CONSTRAINT `promotion_touch_ibfk_1` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `promotion_touch_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`),
  CONSTRAINT `promotion_touch_ibfk_3` FOREIGN KEY (`cooperation_id`) REFERENCES `cooperation` (`id`),
  CONSTRAINT `promotion_touch_ibfk_4` FOREIGN KEY (`unit_id`) REFERENCES `rental_unit` (`id`)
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
  CONSTRAINT `operation_event_ibfk_1` FOREIGN KEY (`actor_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `operation_event_chk_1` CHECK ((((`actor_kind` = _utf8mb4'USER') and (`actor_user_id` is not null)) or ((`actor_kind` = _utf8mb4'SYSTEM') and (`actor_user_id` is null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 帖子地区与浏览记录

CREATE TABLE IF NOT EXISTS `post_region` (
  `post_id` bigint NOT NULL,
  `province` varchar(50) NOT NULL,
  `city` varchar(50) NOT NULL,
  `district` varchar(50) NOT NULL,
  PRIMARY KEY (`post_id`),
  CONSTRAINT `post_region_ibfk_1` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_post_view` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `user_post_view_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `user_post_view_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_property_view` (
  `user_id` bigint NOT NULL,
  `property_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`property_id`),
  KEY `property_id` (`property_id`),
  CONSTRAINT `user_property_view_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `user_property_view_ibfk_2` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 预约、租赁意向与奖励

CREATE TABLE IF NOT EXISTS `booking` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `unit_id` bigint NOT NULL,
  `property_id` bigint NOT NULL,
  `tenant_user_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `verified_owner_id` bigint NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `starts_at` timestamp(3) NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'REQUESTED',
  `version` bigint NOT NULL DEFAULT '0',
  `property_snapshot_json` json NOT NULL,
  `source_json` json DEFAULT NULL,
  `arrival_reservation_id` bigint DEFAULT NULL,
  `payment_deadline` timestamp(3) NULL DEFAULT NULL,
  `arrived_at` timestamp(3) NULL DEFAULT NULL,
  `arrival_code_hash` char(64) DEFAULT NULL,
  `code_expires_at` timestamp(3) NULL DEFAULT NULL,
  `review_reason` varchar(1000) NOT NULL DEFAULT '',
  `no_show_reported_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `status_changed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_booking_request` (`tenant_user_id`,`request_id`),
  KEY `idx_booking_property_change` (`owner_user_id`,`property_id`,`status_changed_at` DESC,`id` DESC),
  KEY `idx_booking_tenant` (`tenant_user_id`,`id`),
  KEY `idx_booking_owner` (`owner_user_id`,`id`),
  KEY `idx_booking_due` (`status`,`payment_deadline`),
  KEY `idx_booking_attribution` (`tenant_user_id`,`unit_id`,`status`,`created_at`,`id`),
  KEY `unit_id` (`unit_id`),
  KEY `property_id` (`property_id`),
  KEY `verified_owner_id` (`verified_owner_id`),
  KEY `arrival_reservation_id` (`arrival_reservation_id`),
  KEY `idx_booking_arrived_refund` (`status`,`arrived_at`,`id`),
  CONSTRAINT `booking_ibfk_1` FOREIGN KEY (`unit_id`) REFERENCES `rental_unit` (`id`),
  CONSTRAINT `booking_ibfk_2` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `booking_ibfk_3` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `booking_ibfk_4` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `booking_ibfk_5` FOREIGN KEY (`verified_owner_id`) REFERENCES `verified_owner` (`id`),
  CONSTRAINT `booking_ibfk_6` FOREIGN KEY (`arrival_reservation_id`) REFERENCES `wallet_reservation` (`id`),
  CONSTRAINT `booking_chk_1` CHECK ((`tenant_user_id` <> `owner_user_id`)),
  CONSTRAINT `booking_chk_2` CHECK ((`status` in (_utf8mb4'REQUESTED',_utf8mb4'ACCEPTED',_utf8mb4'PAID',_utf8mb4'ARRIVED',_utf8mb4'CANCELLED',_utf8mb4'EXPIRED',_utf8mb4'REVIEW',_utf8mb4'NO_SHOW'))),
  CONSTRAINT `booking_chk_3` CHECK ((`version` >= 0)),
  CONSTRAINT `booking_chk_4` CHECK (((`status` <> _utf8mb4'ACCEPTED') or (`payment_deadline` is not null))),
  CONSTRAINT `booking_chk_5` CHECK (((`status` <> _utf8mb4'ARRIVED') or (`arrived_at` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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

CREATE TABLE IF NOT EXISTS `booking_payment` (
  `booking_id` bigint NOT NULL,
  `amount_fen` bigint NOT NULL DEFAULT '5000',
  `status` varchar(16) NOT NULL,
  `paid_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `disposed_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`booking_id`),
  CONSTRAINT `booking_payment_ibfk_1` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`),
  CONSTRAINT `booking_payment_chk_1` CHECK ((`amount_fen` = 5000)),
  CONSTRAINT `booking_payment_chk_2` CHECK ((`status` in (_utf8mb4'PAID',_utf8mb4'REFUNDED',_utf8mb4'RENT_CREDIT',_utf8mb4'COMPENSATED'))),
  CONSTRAINT `booking_payment_chk_3` CHECK ((((`status` = _utf8mb4'PAID') and (`disposed_at` is null)) or ((`status` <> _utf8mb4'PAID') and (`disposed_at` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `deposit_transaction` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `booking_id` bigint NOT NULL,
  `kind` enum('PAY','REFUND','RENT_CREDIT','COMPENSATE') CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `operation_key` varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `amount_fen` bigint NOT NULL DEFAULT '5000',
  `reason` varchar(500) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_deposit_operation` (`operation_key`),
  UNIQUE KEY `uk_deposit_kind` (`booking_id`,`kind`),
  UNIQUE KEY `uk_deposit_transaction_kind` (`id`,`kind`),
  CONSTRAINT `deposit_transaction_ibfk_1` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`),
  CONSTRAINT `deposit_transaction_chk_1` CHECK ((`amount_fen` = 5000)),
  CONSTRAINT `deposit_transaction_chk_2` CHECK ((`kind` in (_utf8mb4'PAY',_utf8mb4'REFUND',_utf8mb4'RENT_CREDIT',_utf8mb4'COMPENSATE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `deposit_entry` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `transaction_id` bigint NOT NULL,
  `from_id` varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `to_id` varchar(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `kind` enum('PAY','REFUND','RENT_CREDIT','COMPENSATE') CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `amount_fen` bigint NOT NULL DEFAULT '5000',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_deposit_entry_transaction` (`transaction_id`),
  KEY `fk_deposit_entry_transaction_kind` (`transaction_id`,`kind`),
  CONSTRAINT `fk_deposit_entry_transaction_kind` FOREIGN KEY (`transaction_id`, `kind`) REFERENCES `deposit_transaction` (`id`, `kind`),
  CONSTRAINT `ck_deposit_entry_amount` CHECK ((`amount_fen` = 5000)),
  CONSTRAINT `ck_deposit_entry_direction` CHECK ((((`kind` = _utf8mb4'PAY') and (`to_id` = _utf8mb4'PLATFORM_ESCROW') and regexp_like(`from_id`,_utf8mb4'^[1-9][0-9]{0,18}$',_utf8mb4'c')) or ((`kind` in (_utf8mb4'REFUND',_utf8mb4'RENT_CREDIT',_utf8mb4'COMPENSATE')) and (`from_id` = _utf8mb4'PLATFORM_ESCROW') and regexp_like(`to_id`,_utf8mb4'^[1-9][0-9]{0,18}$',_utf8mb4'c')))),
  CONSTRAINT `ck_deposit_entry_kind` CHECK ((`kind` in (_utf8mb4'PAY',_utf8mb4'REFUND',_utf8mb4'RENT_CREDIT',_utf8mb4'COMPENSATE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `attendance_window` (
  `tenant_user_id` bigint NOT NULL,
  `verified_owner_id` bigint NOT NULL,
  `window_started_at` timestamp(3) NOT NULL,
  `first_booking_id` bigint NOT NULL,
  PRIMARY KEY (`tenant_user_id`,`verified_owner_id`),
  KEY `verified_owner_id` (`verified_owner_id`),
  KEY `first_booking_id` (`first_booking_id`),
  CONSTRAINT `attendance_window_ibfk_1` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `attendance_window_ibfk_2` FOREIGN KEY (`verified_owner_id`) REFERENCES `verified_owner` (`id`),
  CONSTRAINT `attendance_window_ibfk_3` FOREIGN KEY (`first_booking_id`) REFERENCES `booking` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `lease_intent` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `booking_id` bigint NOT NULL,
  `unit_id` bigint NOT NULL,
  `tenant_user_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `source_json` json DEFAULT NULL,
  `deal_reservation_id` bigint DEFAULT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'DRAFT',
  `owner_confirmed` tinyint(1) NOT NULL DEFAULT '0',
  `tenant_confirmed` tinyint(1) NOT NULL DEFAULT '0',
  `owner_evidence_json` json NOT NULL,
  `tenant_evidence_json` json NOT NULL,
  `deadline` timestamp(3) NOT NULL,
  `version` bigint NOT NULL DEFAULT '0',
  `review_reason` varchar(1000) NOT NULL DEFAULT '',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `active_unit` bigint GENERATED ALWAYS AS ((case when (`status` in (_utf8mb4'DRAFT',_utf8mb4'REVIEW',_utf8mb4'DISPUTED',_utf8mb4'ACTIVE')) then `unit_id` else NULL end)) STORED,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_intent_active_unit` (`active_unit`),
  KEY `idx_intent_due` (`status`,`deadline`),
  KEY `booking_id` (`booking_id`),
  KEY `unit_id` (`unit_id`),
  KEY `tenant_user_id` (`tenant_user_id`),
  KEY `owner_user_id` (`owner_user_id`),
  KEY `deal_reservation_id` (`deal_reservation_id`),
  CONSTRAINT `lease_intent_ibfk_1` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`),
  CONSTRAINT `lease_intent_ibfk_2` FOREIGN KEY (`unit_id`) REFERENCES `rental_unit` (`id`),
  CONSTRAINT `lease_intent_ibfk_3` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `lease_intent_ibfk_4` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `lease_intent_ibfk_5` FOREIGN KEY (`deal_reservation_id`) REFERENCES `wallet_reservation` (`id`),
  CONSTRAINT `lease_intent_chk_1` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'REVIEW',_utf8mb4'DISPUTED',_utf8mb4'ACTIVE',_utf8mb4'REJECTED',_utf8mb4'EXPIRED',_utf8mb4'CANCELLED',_utf8mb4'ENDED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `reward_claim` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `booking_id` bigint NOT NULL,
  `intent_id` bigint DEFAULT NULL,
  `kind` varchar(24) NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `creator_user_id` bigint NOT NULL,
  `reservation_id` bigint NOT NULL,
  `gross_fen` bigint NOT NULL,
  `fee_fen` bigint NOT NULL,
  `net_fen` bigint NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'WAITING',
  `eligible_at` timestamp(3) NOT NULL,
  `reason` varchar(1000) NOT NULL DEFAULT '',
  `settled_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_reward_reservation` (`reservation_id`),
  UNIQUE KEY `uk_reward_booking` (`booking_id`,`kind`),
  KEY `intent_id` (`intent_id`),
  KEY `owner_user_id` (`owner_user_id`),
  KEY `creator_user_id` (`creator_user_id`),
  KEY `idx_reward_due` (`status`,`eligible_at`),
  CONSTRAINT `reward_claim_ibfk_1` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`),
  CONSTRAINT `reward_claim_ibfk_2` FOREIGN KEY (`intent_id`) REFERENCES `lease_intent` (`id`),
  CONSTRAINT `reward_claim_ibfk_3` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `reward_claim_ibfk_4` FOREIGN KEY (`creator_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `reward_claim_ibfk_5` FOREIGN KEY (`reservation_id`) REFERENCES `wallet_reservation` (`id`),
  CONSTRAINT `reward_claim_chk_1` CHECK ((`kind` in (_utf8mb4'ARRIVAL_REWARD',_utf8mb4'DEAL_REWARD'))),
  CONSTRAINT `reward_claim_chk_2` CHECK (((`gross_fen` > 0) and (`gross_fen` = (`fee_fen` + `net_fen`)) and (`fee_fen` >= 0) and (`net_fen` >= 0))),
  CONSTRAINT `reward_claim_chk_3` CHECK ((`status` in (_utf8mb4'WAITING',_utf8mb4'DISPUTED',_utf8mb4'SETTLED',_utf8mb4'REJECTED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `booking_outbox` (
  `booking_id` bigint NOT NULL,
  `deliver_at` timestamp(3) NOT NULL,
  `sent` tinyint(1) NOT NULL DEFAULT '0',
  `attempts` int NOT NULL DEFAULT '0',
  `sent_at` timestamp(3) NULL DEFAULT NULL,
  `accept_notice_event_id` bigint DEFAULT NULL,
  `accept_notice_status` varchar(8) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  PRIMARY KEY (`booking_id`),
  UNIQUE KEY `uk_booking_accept_event` (`accept_notice_event_id`),
  KEY `idx_booking_notice_pending` (`accept_notice_status`,`booking_id`),
  KEY `idx_booking_timeout_pending` (`sent`,`booking_id`),
  CONSTRAINT `booking_outbox_ibfk_1` FOREIGN KEY (`booking_id`) REFERENCES `booking` (`id`),
  CONSTRAINT `fk_booking_accept_event` FOREIGN KEY (`accept_notice_event_id`) REFERENCES `operation_event` (`id`),
  CONSTRAINT `ck_booking_accept_notice` CHECK ((((`accept_notice_event_id` is null) and (`accept_notice_status` is null)) or ((`accept_notice_event_id` is not null) and (`accept_notice_status` is not null) and (cast(`accept_notice_status` as char charset binary) in (_utf8mb4'PENDING',_utf8mb4'SENT')))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 用户资料、通知与私信

CREATE TABLE IF NOT EXISTS `user_profile` (
  `user_id` bigint NOT NULL,
  `display_name` varchar(40) NOT NULL,
  `bio` varchar(500) NOT NULL,
  `avatar_file_id` bigint DEFAULT NULL,
  `email` varchar(254) DEFAULT NULL,
  `contact` varchar(100) DEFAULT NULL,
  `updated_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`),
  KEY `fk_user_profile_avatar` (`avatar_file_id`),
  CONSTRAINT `fk_user_profile_avatar` FOREIGN KEY (`avatar_file_id`) REFERENCES `file_object` (`id`),
  CONSTRAINT `user_profile_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `notification` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `event_id` bigint DEFAULT NULL,
  `title` varchar(200) NOT NULL,
  `subject_type` varchar(32) NOT NULL,
  `subject_id` bigint NOT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `source_message_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notification_event` (`user_id`,`event_id`),
  UNIQUE KEY `uk_chat_message_notice` (`user_id`,`subject_type`,`source_message_id`),
  KEY `event_id` (`event_id`),
  KEY `idx_notification_user` (`user_id`,`id`),
  CONSTRAINT `notification_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `notification_ibfk_2` FOREIGN KEY (`event_id`) REFERENCES `operation_event` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `conversation` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_low` bigint NOT NULL,
  `low_scope` enum('PERSONAL','OWNER') DEFAULT NULL,
  `user_high` bigint NOT NULL,
  `high_scope` enum('PERSONAL','OWNER') DEFAULT NULL,
  `legacy_only` tinyint(1) NOT NULL DEFAULT '0',
  `merged_into_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_conversation_scopes` (`user_low`,`low_scope`,`user_high`,`high_scope`),
  KEY `fk_conversation_merge_target` (`merged_into_id`),
  KEY `idx_conversation_high_scope` (`user_high`,`high_scope`,`id`),
  CONSTRAINT `conversation_ibfk_1` FOREIGN KEY (`user_low`) REFERENCES `app_user` (`id`),
  CONSTRAINT `conversation_ibfk_2` FOREIGN KEY (`user_high`) REFERENCES `app_user` (`id`),
  CONSTRAINT `fk_conversation_merge_target` FOREIGN KEY (`merged_into_id`) REFERENCES `conversation` (`id`),
  CONSTRAINT `chk_chat_scopes` CHECK ((((`legacy_only` = false) and (`low_scope` is not null) and (`high_scope` is not null) and (`low_scope` in (_utf8mb4'PERSONAL',_utf8mb4'OWNER')) and (`high_scope` in (_utf8mb4'PERSONAL',_utf8mb4'OWNER'))) or ((`legacy_only` = true) and (`low_scope` is null) and (`high_scope` is null)))),
  CONSTRAINT `chk_conversation_merge_source` CHECK (((`merged_into_id` is null) or (`legacy_only` = true))),
  CONSTRAINT `conversation_chk_1` CHECK ((`user_low` < `user_high`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `conversation_context` (
  `conversation_id` bigint NOT NULL,
  `context_type` varchar(16) NOT NULL,
  `context_id` bigint NOT NULL,
  PRIMARY KEY (`conversation_id`,`context_type`,`context_id`),
  CONSTRAINT `conversation_context_ibfk_1` FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`),
  CONSTRAINT `conversation_context_chk_1` CHECK (((`context_type` in (_utf8mb4'PROPERTY',_utf8mb4'POST',_utf8mb4'COOPERATION')) and (`context_id` > 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `consultation_message` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `conversation_id` bigint NOT NULL,
  `sender_user_id` bigint NOT NULL,
  `body` varchar(1000) NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `context_type` varchar(16) DEFAULT NULL,
  `context_id` bigint DEFAULT NULL,
  `async_notice` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_message_request` (`sender_user_id`,`request_id`),
  KEY `conversation_id` (`conversation_id`,`context_type`,`context_id`),
  KEY `idx_message_conversation` (`conversation_id`,`id`),
  KEY `idx_chat_pending` (`conversation_id`,`async_notice`,`id`),
  CONSTRAINT `consultation_message_ibfk_1` FOREIGN KEY (`conversation_id`, `context_type`, `context_id`) REFERENCES `conversation_context` (`conversation_id`, `context_type`, `context_id`),
  CONSTRAINT `consultation_message_ibfk_2` FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`),
  CONSTRAINT `consultation_message_ibfk_3` FOREIGN KEY (`sender_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `chk_message_source` CHECK ((((`context_type` is null) and (`context_id` is null)) or ((`context_type` is not null) and (`context_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `post_favorite` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `post_favorite_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `post_favorite_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `support_case` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `reporter_user_id` bigint NOT NULL,
  `subject_type` varchar(16) NOT NULL,
  `subject_id` bigint NOT NULL,
  `reason` varchar(1000) NOT NULL,
  `evidence_json` json NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'OPEN',
  `resolution` varchar(1000) NOT NULL DEFAULT '',
  `reviewer_user_id` bigint DEFAULT NULL,
  `version` bigint NOT NULL DEFAULT '0',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `resolved_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  KEY `idx_case_queue` (`status`,`id`),
  KEY `idx_case_reporter` (`reporter_user_id`,`id`),
  CONSTRAINT `support_case_ibfk_1` FOREIGN KEY (`reporter_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `support_case_ibfk_2` FOREIGN KEY (`reviewer_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `support_case_chk_1` CHECK ((`subject_type` in (_utf8mb4'POST',_utf8mb4'BOOKING',_utf8mb4'INTENT',_utf8mb4'REWARD'))),
  CONSTRAINT `support_case_chk_2` CHECK ((`status` in (_utf8mb4'OPEN',_utf8mb4'CLOSED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `reward_reversal` (
  `reward_id` bigint NOT NULL,
  `reviewer_user_id` bigint NOT NULL,
  `reason` varchar(1000) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`reward_id`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  CONSTRAINT `reward_reversal_ibfk_1` FOREIGN KEY (`reward_id`) REFERENCES `reward_claim` (`id`),
  CONSTRAINT `reward_reversal_ibfk_2` FOREIGN KEY (`reviewer_user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 租赁合同、租金与优惠券

CREATE TABLE IF NOT EXISTS `lease_contract` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `intent_id` bigint NOT NULL,
  `unit_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `tenant_user_id` bigint NOT NULL,
  `owner_username` varchar(32) NOT NULL,
  `tenant_username` varchar(32) NOT NULL,
  `monthly_rent_fen` bigint NOT NULL,
  `start_date` date NOT NULL,
  `end_date` date NOT NULL,
  `term_months` int NOT NULL,
  `payment_cycle_months` int NOT NULL,
  `body_text` text NOT NULL,
  `body_sha256` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `status` varchar(24) NOT NULL DEFAULT 'PENDING_SIGNATURE',
  `deadline` timestamp(3) NOT NULL,
  `owner_signed_at` timestamp(3) NOT NULL,
  `tenant_signed_at` timestamp(3) NULL DEFAULT NULL,
  `tenant_signature` varchar(32) DEFAULT NULL,
  `version` bigint NOT NULL DEFAULT '0',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_contract_intent` (`intent_id`),
  KEY `idx_contract_tenant` (`tenant_user_id`,`id`),
  KEY `idx_contract_owner` (`owner_user_id`,`id`),
  KEY `idx_contract_end` (`status`,`end_date`),
  KEY `unit_id` (`unit_id`),
  CONSTRAINT `lease_contract_ibfk_1` FOREIGN KEY (`intent_id`) REFERENCES `lease_intent` (`id`),
  CONSTRAINT `lease_contract_ibfk_2` FOREIGN KEY (`unit_id`) REFERENCES `rental_unit` (`id`),
  CONSTRAINT `lease_contract_ibfk_3` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `lease_contract_ibfk_4` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `lease_contract_chk_1` CHECK ((`owner_user_id` <> `tenant_user_id`)),
  CONSTRAINT `lease_contract_chk_2` CHECK ((`monthly_rent_fen` between 1 and 100000000)),
  CONSTRAINT `lease_contract_chk_3` CHECK ((`term_months` between 1 and 36)),
  CONSTRAINT `lease_contract_chk_4` CHECK ((`payment_cycle_months` in (1,3,6,12))),
  CONSTRAINT `lease_contract_chk_5` CHECK ((`end_date` > `start_date`)),
  CONSTRAINT `lease_contract_chk_6` CHECK ((`version` >= 0)),
  CONSTRAINT `lease_contract_chk_7` CHECK ((`status` in (_utf8mb4'PENDING_SIGNATURE',_utf8mb4'SIGNED',_utf8mb4'ACTIVE',_utf8mb4'CANCELLED',_utf8mb4'EXPIRED',_utf8mb4'DISPUTED',_utf8mb4'ENDED'))),
  CONSTRAINT `lease_contract_chk_8` CHECK ((((`tenant_signed_at` is null) and (`tenant_signature` is null)) or ((`tenant_signed_at` is not null) and (`tenant_signature` is not null)))),
  CONSTRAINT `lease_contract_chk_9` CHECK (((`status` not in (_utf8mb4'SIGNED',_utf8mb4'ACTIVE',_utf8mb4'ENDED')) or (`tenant_signed_at` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `rent_bill` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `contract_id` bigint NOT NULL,
  `period_no` int NOT NULL,
  `period_start` date NOT NULL,
  `period_end` date NOT NULL,
  `due_at` timestamp(3) NOT NULL,
  `amount_fen` bigint NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `paid_at` timestamp(3) NULL DEFAULT NULL,
  `notified_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rent_period` (`contract_id`,`period_no`),
  KEY `idx_rent_due` (`status`,`due_at`,`id`),
  KEY `idx_rent_unnotified_due` (`status`,`notified_at`,`due_at`,`id`),
  CONSTRAINT `rent_bill_ibfk_1` FOREIGN KEY (`contract_id`) REFERENCES `lease_contract` (`id`),
  CONSTRAINT `rent_bill_chk_1` CHECK ((`period_no` between 1 and 36)),
  CONSTRAINT `rent_bill_chk_2` CHECK ((`period_end` > `period_start`)),
  CONSTRAINT `rent_bill_chk_3` CHECK ((`amount_fen` > 0)),
  CONSTRAINT `rent_bill_chk_4` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'PAID',_utf8mb4'CANCELLED'))),
  CONSTRAINT `rent_bill_chk_5` CHECK ((((`status` = _utf8mb4'PAID') and (`paid_at` is not null)) or ((`status` <> _utf8mb4'PAID') and (`paid_at` is null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `coupon_campaign` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `owner_user_id` bigint NOT NULL,
  `name` varchar(80) NOT NULL,
  `threshold_fen` bigint NOT NULL,
  `discount_fen` bigint NOT NULL,
  `total` int NOT NULL,
  `remaining` int NOT NULL,
  `claim_start` timestamp(3) NOT NULL,
  `claim_end` timestamp(3) NOT NULL,
  `use_until` timestamp(3) NOT NULL,
  `status` varchar(12) NOT NULL DEFAULT 'DRAFT',
  `version` bigint NOT NULL DEFAULT '0',
  `stopped_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_coupon_owner` (`owner_user_id`,`id`),
  KEY `idx_coupon_work` (`status`,`id`),
  CONSTRAINT `coupon_campaign_ibfk_1` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `coupon_campaign_chk_1` CHECK (((`total` > 0) and (`remaining` between 0 and `total`))),
  CONSTRAINT `coupon_campaign_chk_2` CHECK (((`threshold_fen` >= 0) and (`discount_fen` > 0))),
  CONSTRAINT `coupon_campaign_chk_3` CHECK (((`claim_start` < `claim_end`) and (`claim_end` <= `use_until`))),
  CONSTRAINT `coupon_campaign_chk_4` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PREPARING',_utf8mb4'OPEN',_utf8mb4'STOPPED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `coupon_claim` (
  `claim_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `campaign_id` bigint NOT NULL,
  `tenant_user_id` bigint NOT NULL,
  `campaign_version` bigint NOT NULL,
  `accepted_at` timestamp(3) NOT NULL,
  `status` varchar(12) NOT NULL,
  `coupon_id` bigint DEFAULT NULL,
  `reason` varchar(160) DEFAULT NULL,
  `return_stock` tinyint(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (`claim_id`),
  KEY `idx_claim_tenant` (`campaign_id`,`tenant_user_id`),
  CONSTRAINT `coupon_claim_ibfk_1` FOREIGN KEY (`campaign_id`) REFERENCES `coupon_campaign` (`id`),
  CONSTRAINT `coupon_claim_chk_1` CHECK ((`status` in (_utf8mb4'PROCESSING',_utf8mb4'SUCCESS',_utf8mb4'FAILED'))),
  CONSTRAINT `coupon_claim_chk_2` CHECK (((`status` = _utf8mb4'SUCCESS') = (`coupon_id` is not null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_coupon` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `claim_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `campaign_id` bigint NOT NULL,
  `tenant_user_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `name` varchar(80) NOT NULL,
  `threshold_fen` bigint NOT NULL,
  `discount_fen` bigint NOT NULL,
  `use_until` timestamp(3) NOT NULL,
  `issued_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `used_at` timestamp(3) NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_coupon_claim` (`claim_id`),
  UNIQUE KEY `uk_coupon_per_tenant` (`campaign_id`,`tenant_user_id`),
  KEY `idx_coupon_wallet` (`tenant_user_id`,`owner_user_id`,`used_at`,`use_until`),
  KEY `owner_user_id` (`owner_user_id`),
  CONSTRAINT `user_coupon_ibfk_1` FOREIGN KEY (`claim_id`) REFERENCES `coupon_claim` (`claim_id`),
  CONSTRAINT `user_coupon_ibfk_2` FOREIGN KEY (`campaign_id`) REFERENCES `coupon_campaign` (`id`),
  CONSTRAINT `user_coupon_ibfk_3` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `user_coupon_ibfk_4` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `user_coupon_chk_1` CHECK (((`discount_fen` > 0) and (`threshold_fen` >= 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `rent_payment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `bill_id` bigint NOT NULL,
  `tenant_user_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `amount_fen` bigint NOT NULL,
  `credit_fen` bigint NOT NULL DEFAULT '0',
  `paid_fen` bigint NOT NULL,
  `deposit_transaction_id` bigint DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `coupon_id` bigint DEFAULT NULL,
  `coupon_discount_fen` bigint NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rent_paid_bill` (`bill_id`),
  UNIQUE KEY `uk_rent_request` (`tenant_user_id`,`request_id`),
  UNIQUE KEY `uk_rent_coupon` (`coupon_id`),
  UNIQUE KEY `uk_rent_deposit_credit` (`deposit_transaction_id`),
  KEY `owner_user_id` (`owner_user_id`),
  CONSTRAINT `rent_payment_ibfk_1` FOREIGN KEY (`coupon_id`) REFERENCES `user_coupon` (`id`),
  CONSTRAINT `rent_payment_ibfk_2` FOREIGN KEY (`bill_id`) REFERENCES `rent_bill` (`id`),
  CONSTRAINT `rent_payment_ibfk_3` FOREIGN KEY (`tenant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `rent_payment_ibfk_4` FOREIGN KEY (`owner_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `rent_payment_ibfk_5` FOREIGN KEY (`deposit_transaction_id`) REFERENCES `deposit_transaction` (`id`),
  CONSTRAINT `ck_rent_coupon_amount` CHECK ((((`coupon_id` is null) and (`coupon_discount_fen` = 0)) or ((`coupon_id` is not null) and (`coupon_discount_fen` > 0)))),
  CONSTRAINT `ck_rent_coupon_total` CHECK (((`amount_fen` > 0) and (`paid_fen` >= 0) and (`amount_fen` = ((`paid_fen` + `credit_fen`) + `coupon_discount_fen`)))),
  CONSTRAINT `rent_payment_chk_1` CHECK ((`tenant_user_id` <> `owner_user_id`)),
  CONSTRAINT `rent_payment_chk_2` CHECK ((((`credit_fen` = 0) and (`deposit_transaction_id` is null)) or ((`credit_fen` = 5000) and (`deposit_transaction_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 房源互动

CREATE TABLE IF NOT EXISTS `property_stats_version` (
  `property_id` bigint NOT NULL,
  `version` bigint NOT NULL,
  PRIMARY KEY (`property_id`),
  CONSTRAINT `property_stats_version_ibfk_1` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `property_stats_version_chk_1` CHECK ((`version` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_post_like` (
  `property_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`property_id`,`user_id`),
  KEY `idx_property_like_user` (`user_id`,`property_id`),
  CONSTRAINT `property_post_like_ibfk_1` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `property_post_like_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_post_favorite` (
  `property_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`property_id`,`user_id`),
  KEY `idx_property_favorite_user` (`user_id`,`property_id`),
  CONSTRAINT `property_post_favorite_ibfk_1` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `property_post_favorite_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_post_comment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `property_id` bigint NOT NULL,
  `author_user_id` bigint NOT NULL,
  `body` varchar(1000) NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `deleted` tinyint(1) NOT NULL DEFAULT '0',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_property_comment_request` (`property_id`,`author_user_id`,`request_id`),
  KEY `idx_property_comment_list` (`property_id`,`deleted`,`id`),
  KEY `author_user_id` (`author_user_id`),
  CONSTRAINT `property_post_comment_ibfk_1` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `property_post_comment_ibfk_2` FOREIGN KEY (`author_user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 关注与社交通知

CREATE TABLE IF NOT EXISTS `user_follow` (
  `follower_user_id` bigint NOT NULL,
  `followed_user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`follower_user_id`,`followed_user_id`),
  KEY `idx_followed` (`followed_user_id`,`follower_user_id`),
  CONSTRAINT `user_follow_ibfk_1` FOREIGN KEY (`follower_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `user_follow_ibfk_2` FOREIGN KEY (`followed_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `user_follow_chk_1` CHECK ((`follower_user_id` <> `followed_user_id`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_comment_reply` (
  `comment_id` bigint NOT NULL,
  `reply_to_comment_id` bigint NOT NULL,
  PRIMARY KEY (`comment_id`),
  KEY `reply_to_comment_id` (`reply_to_comment_id`),
  CONSTRAINT `property_comment_reply_ibfk_1` FOREIGN KEY (`comment_id`) REFERENCES `property_post_comment` (`id`),
  CONSTRAINT `property_comment_reply_ibfk_2` FOREIGN KEY (`reply_to_comment_id`) REFERENCES `property_post_comment` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `social_notification` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `recipient_user_id` bigint NOT NULL,
  `actor_user_id` bigint NOT NULL,
  `kind` varchar(16) NOT NULL,
  `property_id` bigint DEFAULT NULL,
  `comment_id` bigint DEFAULT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `source_event_id` varchar(96) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_social_notification_source` (`recipient_user_id`,`source_event_id`),
  KEY `idx_social_notification_inbox` (`recipient_user_id`,`kind`,`id`),
  KEY `actor_user_id` (`actor_user_id`),
  KEY `property_id` (`property_id`),
  KEY `comment_id` (`comment_id`),
  CONSTRAINT `social_notification_ibfk_1` FOREIGN KEY (`recipient_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `social_notification_ibfk_2` FOREIGN KEY (`actor_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `social_notification_ibfk_3` FOREIGN KEY (`property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `social_notification_ibfk_4` FOREIGN KEY (`comment_id`) REFERENCES `property_post_comment` (`id`),
  CONSTRAINT `social_notification_chk_1` CHECK ((`kind` in (_utf8mb4'COMMENT',_utf8mb4'LIKE',_utf8mb4'FAVORITE',_utf8mb4'FOLLOW'))),
  CONSTRAINT `social_notification_chk_2` CHECK ((`recipient_user_id` <> `actor_user_id`)),
  CONSTRAINT `social_notification_chk_3` CHECK ((((`kind` = _utf8mb4'FOLLOW') and (`property_id` is null) and (`comment_id` is null)) or ((`kind` in (_utf8mb4'LIKE',_utf8mb4'FAVORITE')) and (`property_id` is not null) and (`comment_id` is null)) or ((`kind` = _utf8mb4'COMMENT') and (`property_id` is not null) and (`comment_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 社区评论与点赞

CREATE TABLE IF NOT EXISTS `community_post_comment` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `post_id` bigint NOT NULL,
  `author_user_id` bigint NOT NULL,
  `body` varchar(1000) NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `reply_to_comment_id` bigint DEFAULT NULL,
  `deleted` tinyint(1) NOT NULL DEFAULT '0',
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_post_comment_request` (`post_id`,`author_user_id`,`request_id`),
  KEY `idx_post_comment_list` (`post_id`,`deleted`,`id`),
  KEY `author_user_id` (`author_user_id`),
  KEY `reply_to_comment_id` (`reply_to_comment_id`),
  CONSTRAINT `community_post_comment_ibfk_1` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`),
  CONSTRAINT `community_post_comment_ibfk_2` FOREIGN KEY (`author_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `community_post_comment_ibfk_3` FOREIGN KEY (`reply_to_comment_id`) REFERENCES `community_post_comment` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `community_comment_like` (
  `comment_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`comment_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `community_comment_like_ibfk_1` FOREIGN KEY (`comment_id`) REFERENCES `community_post_comment` (`id`),
  CONSTRAINT `community_comment_like_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_comment_like` (
  `comment_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`comment_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `property_comment_like_ibfk_1` FOREIGN KEY (`comment_id`) REFERENCES `property_post_comment` (`id`),
  CONSTRAINT `property_comment_like_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 帖子分享

CREATE TABLE IF NOT EXISTS `message_post_share` (
  `message_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  PRIMARY KEY (`message_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `message_post_share_ibfk_1` FOREIGN KEY (`message_id`) REFERENCES `consultation_message` (`id`),
  CONSTRAINT `message_post_share_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `post_share_request` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `sender_user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `note` varchar(1000) NOT NULL,
  `recipients_json` json NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_post_share_request` (`sender_user_id`,`request_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `post_share_request_ibfk_1` FOREIGN KEY (`sender_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `post_share_request_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `post_share_recipient` (
  `request_id` bigint NOT NULL,
  `recipient_user_id` bigint NOT NULL,
  `conversation_id` bigint NOT NULL,
  `post_message_id` bigint NOT NULL,
  `note_message_id` bigint DEFAULT NULL,
  PRIMARY KEY (`request_id`,`conversation_id`),
  UNIQUE KEY `uk_share_post_message` (`post_message_id`),
  KEY `recipient_user_id` (`recipient_user_id`),
  KEY `conversation_id` (`conversation_id`),
  KEY `note_message_id` (`note_message_id`),
  CONSTRAINT `post_share_recipient_ibfk_1` FOREIGN KEY (`request_id`) REFERENCES `post_share_request` (`id`),
  CONSTRAINT `post_share_recipient_ibfk_2` FOREIGN KEY (`recipient_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `post_share_recipient_ibfk_3` FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`),
  CONSTRAINT `post_share_recipient_ibfk_4` FOREIGN KEY (`post_message_id`) REFERENCES `consultation_message` (`id`),
  CONSTRAINT `post_share_recipient_ibfk_5` FOREIGN KEY (`note_message_id`) REFERENCES `consultation_message` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `community_post_like` (
  `post_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`post_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `community_post_like_ibfk_1` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`),
  CONSTRAINT `community_post_like_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 房东产权申请

CREATE TABLE IF NOT EXISTS `owner_housing_application` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `applicant_user_id` bigint NOT NULL,
  `identity_application_id` bigint DEFAULT NULL,
  `request_id` char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `legal_name` varchar(80) NOT NULL,
  `certificate_file_ids_json` json NOT NULL,
  `certificate_number` varchar(160) NOT NULL,
  `property_location` varchar(200) NOT NULL,
  `status` varchar(16) NOT NULL DEFAULT 'PENDING',
  `reviewer_user_id` bigint DEFAULT NULL,
  `review_reason` varchar(500) DEFAULT NULL,
  `reviewed_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `rental_property_id` bigint DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_housing_request` (`applicant_user_id`,`request_id`),
  UNIQUE KEY `uk_housing_identity` (`identity_application_id`),
  UNIQUE KEY `uk_housing_listing` (`rental_property_id`),
  KEY `idx_housing_review` (`status`,`id`),
  KEY `idx_housing_certificate` (`applicant_user_id`,`certificate_number`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  CONSTRAINT `owner_housing_application_ibfk_1` FOREIGN KEY (`applicant_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `owner_housing_application_ibfk_2` FOREIGN KEY (`identity_application_id`) REFERENCES `owner_application` (`id`),
  CONSTRAINT `owner_housing_application_ibfk_3` FOREIGN KEY (`reviewer_user_id`) REFERENCES `app_user` (`id`),
  CONSTRAINT `owner_housing_application_ibfk_4` FOREIGN KEY (`rental_property_id`) REFERENCES `rental_property` (`id`),
  CONSTRAINT `owner_housing_application_chk_1` CHECK (((json_type(`certificate_file_ids_json`) = _utf8mb4'ARRAY') and (json_length(`certificate_file_ids_json`) between 1 and 10))),
  CONSTRAINT `owner_housing_application_chk_2` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED'))),
  CONSTRAINT `owner_housing_application_chk_3` CHECK ((((`status` = _utf8mb4'PENDING') and (`reviewer_user_id` is null) and (`reviewed_at` is null)) or ((`status` <> _utf8mb4'PENDING') and (`reviewer_user_id` is not null) and (`reviewed_at` is not null)))),
  CONSTRAINT `owner_housing_application_chk_4` CHECK (((`rental_property_id` is null) or (`status` = _utf8mb4'APPROVED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 业务事件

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

-- 首页排行

CREATE TABLE IF NOT EXISTS `home_rank_build` (
  `singleton` tinyint NOT NULL,
  `generation` char(36) CHARACTER SET ascii COLLATE ascii_general_ci DEFAULT NULL,
  `published_generation` char(36) CHARACTER SET ascii COLLATE ascii_general_ci DEFAULT NULL,
  PRIMARY KEY (`singleton`),
  CONSTRAINT `home_rank_build_chk_1` CHECK ((`singleton` = 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `home_rank_dirty` (
  `post_id` bigint NOT NULL,
  PRIMARY KEY (`post_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 消息已读、通知与工作台汇总

CREATE TABLE IF NOT EXISTS `chat_read_cursor` (
  `conversation_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `message_id` bigint NOT NULL,
  `read_at` timestamp(3) NOT NULL,
  PRIMARY KEY (`conversation_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `chat_read_cursor_ibfk_1` FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`),
  CONSTRAINT `chat_read_cursor_ibfk_2` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `business_notice_entry` (
  `notice_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `audience` enum('TENANT','OWNER','CREATOR','OWNER_HINT') NOT NULL,
  `title` varchar(200) NOT NULL,
  `subject_type` varchar(32) NOT NULL,
  `subject_id` bigint NOT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `display_title` varchar(200) NOT NULL DEFAULT '',
  `display_intro` text,
  `action` varchar(64) DEFAULT NULL,
  `booking_id` bigint DEFAULT NULL,
  `contract_id` bigint DEFAULT NULL,
  `home_title` text,
  `created_at` timestamp(3) NOT NULL,
  PRIMARY KEY (`notice_id`),
  KEY `idx_inbox_user` (`user_id`,`created_at` DESC,`notice_id` DESC),
  KEY `idx_inbox_unread` (`user_id`,`read_at`,`created_at` DESC,`notice_id` DESC),
  KEY `idx_inbox_workspace` (`user_id`,`audience`,`created_at` DESC,`notice_id` DESC),
  CONSTRAINT `business_notice_entry_ibfk_1` FOREIGN KEY (`notice_id`) REFERENCES `notification` (`id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `business_notice_wording` (
  `subject_type` varchar(32) NOT NULL,
  `action` varchar(64) NOT NULL,
  `title` varchar(200) NOT NULL,
  `intro_subject` varchar(64) NOT NULL,
  PRIMARY KEY (`subject_type`,`action`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `owner_booking_summary` (
  `booking_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `status` varchar(24) NOT NULL,
  `version` bigint NOT NULL,
  PRIMARY KEY (`booking_id`),
  KEY `idx_owner_visit_status` (`owner_user_id`,`status`,`booking_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `owner_contract_summary` (
  `contract_id` bigint NOT NULL,
  `owner_user_id` bigint NOT NULL,
  `pending_bills` int NOT NULL,
  `pending_fen` bigint NOT NULL,
  PRIMARY KEY (`contract_id`),
  KEY `idx_owner_bills` (`owner_user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `creator_reward_summary` (
  `reward_id` bigint NOT NULL,
  `creator_user_id` bigint NOT NULL,
  `net_fen` bigint NOT NULL,
  PRIMARY KEY (`reward_id`),
  KEY `idx_creator_net` (`creator_user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `workspace_event_receipt` (
  `consumer` varchar(16) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  `event_key` varchar(128) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  PRIMARY KEY (`consumer`,`event_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `notice_backfill_progress` (
  `singleton` tinyint NOT NULL,
  `last_id` bigint NOT NULL,
  `upper_id` bigint NOT NULL,
  PRIMARY KEY (`singleton`),
  CONSTRAINT `notice_backfill_progress_chk_1` CHECK ((`singleton` = 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
