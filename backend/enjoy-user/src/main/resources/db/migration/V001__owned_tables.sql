SET NAMES utf8mb4;

SET SESSION innodb_ft_enable_stopword=OFF;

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

CREATE TABLE IF NOT EXISTS `creator_profile` (
  `user_id` bigint NOT NULL,
  `display_name` varchar(40) NOT NULL,
  `bio` varchar(500) NOT NULL,
  `rules_version` varchar(24) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`),
  CONSTRAINT `creator_profile_ibfk_1` FOREIGN KEY (`user_id`) REFERENCES `app_user` (`id`)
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
  CONSTRAINT `creator_application_chk_1` CHECK ((`agree_rules` = true)),
  CONSTRAINT `creator_application_chk_2` CHECK ((((`sample_type` = _utf8mb4'DRAFT') and (`post_id` is null)) or ((`sample_type` = _utf8mb4'POST') and (`post_id` is not null)))),
  CONSTRAINT `creator_application_chk_3` CHECK (((json_type(`photo_ids_json`) = _utf8mb4'ARRAY') and (json_length(`photo_ids_json`) <= 9))),
  CONSTRAINT `creator_application_chk_4` CHECK ((((`status` = _utf8mb4'PENDING') and (`reviewer_user_id` is null) and (`reviewed_at` is null)) or ((`status` in (_utf8mb4'APPROVED',_utf8mb4'REJECTED')) and (`reviewer_user_id` is not null) and (`reviewed_at` is not null)))),
  CONSTRAINT `creator_application_chk_5` CHECK (((`status` <> _utf8mb4'REJECTED') or ((`review_reason` is not null) and (char_length(trim(`review_reason`)) > 0))))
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
  CONSTRAINT `owner_housing_application_chk_1` CHECK (((json_type(`certificate_file_ids_json`) = _utf8mb4'ARRAY') and (json_length(`certificate_file_ids_json`) between 1 and 10))),
  CONSTRAINT `owner_housing_application_chk_2` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED'))),
  CONSTRAINT `owner_housing_application_chk_3` CHECK ((((`status` = _utf8mb4'PENDING') and (`reviewer_user_id` is null) and (`reviewed_at` is null)) or ((`status` <> _utf8mb4'PENDING') and (`reviewer_user_id` is not null) and (`reviewed_at` is not null)))),
  CONSTRAINT `owner_housing_application_chk_4` CHECK (((`rental_property_id` is null) or (`status` = _utf8mb4'APPROVED')))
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
