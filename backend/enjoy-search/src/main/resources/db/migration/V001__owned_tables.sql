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
