SET NAMES utf8mb4;

SET SESSION innodb_ft_enable_stopword=OFF;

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
  event_source varchar(16) CHARACTER SET ascii NOT NULL DEFAULT 'legacy',
  KEY idx_case_recipient(user_id,subject_type,subject_id),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notification_event` (event_source,`user_id`,`event_id`),
  UNIQUE KEY `uk_chat_message_notice` (`user_id`,`subject_type`,`source_message_id`),
  KEY `event_id` (`event_id`),
  KEY `idx_notification_user` (`user_id`,`id`)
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
  CONSTRAINT `chk_message_source` CHECK ((((`context_type` is null) and (`context_id` is null)) or ((`context_type` is not null) and (`context_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `social_notification_00` (
  `id` bigint NOT NULL,
  `recipient_user_id` bigint NOT NULL,
  `actor_user_id` bigint NOT NULL,
  `kind` varchar(16) NOT NULL,
  `property_id` bigint DEFAULT NULL,
  `comment_id` bigint DEFAULT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `source_event_id` varchar(96) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  KEY idx_social_time(recipient_user_id,kind,created_at DESC,id DESC),
  KEY idx_social_unread(recipient_user_id,read_at,kind),
  KEY idx_social_feed(recipient_user_id,created_at DESC,id DESC),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_social_notification_00_source` (`recipient_user_id`,`source_event_id`),
  KEY `idx_social_notification_00_inbox` (`recipient_user_id`,`kind`,`id`),
  KEY `actor_user_id` (`actor_user_id`),
  KEY `property_id` (`property_id`),
  KEY `comment_id` (`comment_id`),
  CONSTRAINT `social_notification_00_chk_1` CHECK ((`kind` in (_utf8mb4'COMMENT',_utf8mb4'LIKE',_utf8mb4'FAVORITE',_utf8mb4'FOLLOW'))),
  CONSTRAINT `social_notification_00_chk_2` CHECK ((`recipient_user_id` <> `actor_user_id`)),
  CONSTRAINT `social_notification_00_chk_3` CHECK ((((`kind` = _utf8mb4'FOLLOW') and (`property_id` is null) and (`comment_id` is null)) or ((`kind` in (_utf8mb4'LIKE',_utf8mb4'FAVORITE')) and (`property_id` is not null) and (`comment_id` is null)) or ((`kind` = _utf8mb4'COMMENT') and (`property_id` is not null) and (`comment_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `social_notification_01` (
  `id` bigint NOT NULL,
  `recipient_user_id` bigint NOT NULL,
  `actor_user_id` bigint NOT NULL,
  `kind` varchar(16) NOT NULL,
  `property_id` bigint DEFAULT NULL,
  `comment_id` bigint DEFAULT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `source_event_id` varchar(96) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  KEY idx_social_time(recipient_user_id,kind,created_at DESC,id DESC),
  KEY idx_social_unread(recipient_user_id,read_at,kind),
  KEY idx_social_feed(recipient_user_id,created_at DESC,id DESC),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_social_notification_01_source` (`recipient_user_id`,`source_event_id`),
  KEY `idx_social_notification_01_inbox` (`recipient_user_id`,`kind`,`id`),
  KEY `actor_user_id` (`actor_user_id`),
  KEY `property_id` (`property_id`),
  KEY `comment_id` (`comment_id`),
  CONSTRAINT `social_notification_01_chk_1` CHECK ((`kind` in (_utf8mb4'COMMENT',_utf8mb4'LIKE',_utf8mb4'FAVORITE',_utf8mb4'FOLLOW'))),
  CONSTRAINT `social_notification_01_chk_2` CHECK ((`recipient_user_id` <> `actor_user_id`)),
  CONSTRAINT `social_notification_01_chk_3` CHECK ((((`kind` = _utf8mb4'FOLLOW') and (`property_id` is null) and (`comment_id` is null)) or ((`kind` in (_utf8mb4'LIKE',_utf8mb4'FAVORITE')) and (`property_id` is not null) and (`comment_id` is null)) or ((`kind` = _utf8mb4'COMMENT') and (`property_id` is not null) and (`comment_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `social_notification_02` (
  `id` bigint NOT NULL,
  `recipient_user_id` bigint NOT NULL,
  `actor_user_id` bigint NOT NULL,
  `kind` varchar(16) NOT NULL,
  `property_id` bigint DEFAULT NULL,
  `comment_id` bigint DEFAULT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `source_event_id` varchar(96) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  KEY idx_social_time(recipient_user_id,kind,created_at DESC,id DESC),
  KEY idx_social_unread(recipient_user_id,read_at,kind),
  KEY idx_social_feed(recipient_user_id,created_at DESC,id DESC),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_social_notification_02_source` (`recipient_user_id`,`source_event_id`),
  KEY `idx_social_notification_02_inbox` (`recipient_user_id`,`kind`,`id`),
  KEY `actor_user_id` (`actor_user_id`),
  KEY `property_id` (`property_id`),
  KEY `comment_id` (`comment_id`),
  CONSTRAINT `social_notification_02_chk_1` CHECK ((`kind` in (_utf8mb4'COMMENT',_utf8mb4'LIKE',_utf8mb4'FAVORITE',_utf8mb4'FOLLOW'))),
  CONSTRAINT `social_notification_02_chk_2` CHECK ((`recipient_user_id` <> `actor_user_id`)),
  CONSTRAINT `social_notification_02_chk_3` CHECK ((((`kind` = _utf8mb4'FOLLOW') and (`property_id` is null) and (`comment_id` is null)) or ((`kind` in (_utf8mb4'LIKE',_utf8mb4'FAVORITE')) and (`property_id` is not null) and (`comment_id` is null)) or ((`kind` = _utf8mb4'COMMENT') and (`property_id` is not null) and (`comment_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `social_notification_03` (
  `id` bigint NOT NULL,
  `recipient_user_id` bigint NOT NULL,
  `actor_user_id` bigint NOT NULL,
  `kind` varchar(16) NOT NULL,
  `property_id` bigint DEFAULT NULL,
  `comment_id` bigint DEFAULT NULL,
  `read_at` timestamp(3) NULL DEFAULT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `source_event_id` varchar(96) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL,
  KEY idx_social_time(recipient_user_id,kind,created_at DESC,id DESC),
  KEY idx_social_unread(recipient_user_id,read_at,kind),
  KEY idx_social_feed(recipient_user_id,created_at DESC,id DESC),
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_social_notification_03_source` (`recipient_user_id`,`source_event_id`),
  KEY `idx_social_notification_03_inbox` (`recipient_user_id`,`kind`,`id`),
  KEY `actor_user_id` (`actor_user_id`),
  KEY `property_id` (`property_id`),
  KEY `comment_id` (`comment_id`),
  CONSTRAINT `social_notification_03_chk_1` CHECK ((`kind` in (_utf8mb4'COMMENT',_utf8mb4'LIKE',_utf8mb4'FAVORITE',_utf8mb4'FOLLOW'))),
  CONSTRAINT `social_notification_03_chk_2` CHECK ((`recipient_user_id` <> `actor_user_id`)),
  CONSTRAINT `social_notification_03_chk_3` CHECK ((((`kind` = _utf8mb4'FOLLOW') and (`property_id` is null) and (`comment_id` is null)) or ((`kind` in (_utf8mb4'LIKE',_utf8mb4'FAVORITE')) and (`property_id` is not null) and (`comment_id` is null)) or ((`kind` = _utf8mb4'COMMENT') and (`property_id` is not null) and (`comment_id` is not null))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `message_post_share` (
  `message_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  PRIMARY KEY (`message_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `message_post_share_ibfk_1` FOREIGN KEY (`message_id`) REFERENCES `consultation_message` (`id`)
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
  KEY `post_id` (`post_id`)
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
  CONSTRAINT `post_share_recipient_ibfk_3` FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`),
  CONSTRAINT `post_share_recipient_ibfk_4` FOREIGN KEY (`post_message_id`) REFERENCES `consultation_message` (`id`),
  CONSTRAINT `post_share_recipient_ibfk_5` FOREIGN KEY (`note_message_id`) REFERENCES `consultation_message` (`id`)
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

CREATE TABLE IF NOT EXISTS `chat_read_cursor` (
  `conversation_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `message_id` bigint NOT NULL,
  `read_at` timestamp(3) NOT NULL,
  PRIMARY KEY (`conversation_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `chat_read_cursor_ibfk_1` FOREIGN KEY (`conversation_id`) REFERENCES `conversation` (`id`)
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

CREATE TABLE IF NOT EXISTS `notice_backfill_progress` (
  `singleton` tinyint NOT NULL,
  `last_id` bigint NOT NULL,
  `upper_id` bigint NOT NULL,
  PRIMARY KEY (`singleton`),
  CONSTRAINT `notice_backfill_progress_chk_1` CHECK ((`singleton` = 1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
