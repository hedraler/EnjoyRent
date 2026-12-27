SET NAMES utf8mb4;

SET SESSION innodb_ft_enable_stopword=OFF;

CREATE TABLE IF NOT EXISTS `maintenance_gate` (
  `resource_name` varchar(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  PRIMARY KEY (`resource_name`)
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
  CONSTRAINT `community_post_ibfk_2` FOREIGN KEY (`cooperation_id`) REFERENCES `cooperation` (`id`),
  CONSTRAINT `community_post_chk_1` CHECK ((`status` in (_utf8mb4'PUBLIC',_utf8mb4'HIDDEN'))),
  CONSTRAINT `community_post_chk_2` CHECK ((json_length(`photo_ids_json`) <= 9))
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
  CONSTRAINT `promotion_touch_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`),
  CONSTRAINT `promotion_touch_ibfk_3` FOREIGN KEY (`cooperation_id`) REFERENCES `cooperation` (`id`)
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

CREATE TABLE IF NOT EXISTS `post_region` (
  `post_id` bigint NOT NULL,
  `province` varchar(50) NOT NULL,
  `city` varchar(50) NOT NULL,
  `district` varchar(50) NOT NULL,
  PRIMARY KEY (`post_id`),
  CONSTRAINT `post_region_ibfk_1` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_post_view_00` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `user_post_view_00_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_post_view_01` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `user_post_view_01_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_post_view_02` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `user_post_view_02_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_post_view_03` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `user_post_view_03_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_property_view_00` (
  `user_id` bigint NOT NULL,
  `property_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`property_id`),
  KEY `property_id` (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_property_view_01` (
  `user_id` bigint NOT NULL,
  `property_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`property_id`),
  KEY `property_id` (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_property_view_02` (
  `user_id` bigint NOT NULL,
  `property_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`property_id`),
  KEY `property_id` (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_property_view_03` (
  `user_id` bigint NOT NULL,
  `property_id` bigint NOT NULL,
  `viewed_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`property_id`),
  KEY `property_id` (`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `post_favorite` (
  `user_id` bigint NOT NULL,
  `post_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`user_id`,`post_id`),
  KEY `post_id` (`post_id`),
  CONSTRAINT `post_favorite_ibfk_2` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_stats_version` (
  `property_id` bigint NOT NULL,
  `version` bigint NOT NULL,
  PRIMARY KEY (`property_id`),
  CONSTRAINT `property_stats_version_chk_1` CHECK ((`version` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_post_like` (
  `property_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`property_id`,`user_id`),
  KEY `idx_property_like_user` (`user_id`,`property_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_post_favorite` (
  `property_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`property_id`,`user_id`),
  KEY `idx_property_favorite_user` (`user_id`,`property_id`)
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
  KEY `author_user_id` (`author_user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `user_follow` (
  `follower_user_id` bigint NOT NULL,
  `followed_user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`follower_user_id`,`followed_user_id`),
  KEY `idx_followed` (`followed_user_id`,`follower_user_id`),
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
  CONSTRAINT `community_post_comment_ibfk_3` FOREIGN KEY (`reply_to_comment_id`) REFERENCES `community_post_comment` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `community_comment_like` (
  `comment_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`comment_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `community_comment_like_ibfk_1` FOREIGN KEY (`comment_id`) REFERENCES `community_post_comment` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `property_comment_like` (
  `comment_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`comment_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `property_comment_like_ibfk_1` FOREIGN KEY (`comment_id`) REFERENCES `property_post_comment` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `community_post_like` (
  `post_id` bigint NOT NULL,
  `user_id` bigint NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`post_id`,`user_id`),
  KEY `user_id` (`user_id`),
  CONSTRAINT `community_post_like_ibfk_1` FOREIGN KEY (`post_id`) REFERENCES `community_post` (`id`)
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
