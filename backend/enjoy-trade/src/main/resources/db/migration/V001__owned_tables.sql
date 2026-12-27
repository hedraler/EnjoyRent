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
  unit_id bigint NULL,
  request_id varchar(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  UNIQUE KEY uk_case_request(reporter_user_id, request_id),
  PRIMARY KEY (`id`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  KEY `idx_case_queue` (`status`,`id`),
  KEY `idx_case_reporter` (`reporter_user_id`,`id`),
  CONSTRAINT `support_case_chk_1` CHECK ((`subject_type` in (_utf8mb4'PROPERTY',_utf8mb4'POST',_utf8mb4'BOOKING',_utf8mb4'INTENT',_utf8mb4'REWARD'))),
  CONSTRAINT `support_case_chk_2` CHECK ((`status` in (_utf8mb4'OPEN',_utf8mb4'CLOSED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS `reward_reversal` (
  `reward_id` bigint NOT NULL,
  `reviewer_user_id` bigint NOT NULL,
  `reason` varchar(1000) NOT NULL,
  `created_at` timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (`reward_id`),
  KEY `reviewer_user_id` (`reviewer_user_id`),
  CONSTRAINT `reward_reversal_ibfk_1` FOREIGN KEY (`reward_id`) REFERENCES `reward_claim` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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
  CONSTRAINT `rent_payment_ibfk_5` FOREIGN KEY (`deposit_transaction_id`) REFERENCES `deposit_transaction` (`id`),
  CONSTRAINT `ck_rent_coupon_amount` CHECK ((((`coupon_id` is null) and (`coupon_discount_fen` = 0)) or ((`coupon_id` is not null) and (`coupon_discount_fen` > 0)))),
  CONSTRAINT `ck_rent_coupon_total` CHECK (((`amount_fen` > 0) and (`paid_fen` >= 0) and (`amount_fen` = ((`paid_fen` + `credit_fen`) + `coupon_discount_fen`)))),
  CONSTRAINT `rent_payment_chk_1` CHECK ((`tenant_user_id` <> `owner_user_id`)),
  CONSTRAINT `rent_payment_chk_2` CHECK ((((`credit_fen` = 0) and (`deposit_transaction_id` is null)) or ((`credit_fen` = 5000) and (`deposit_transaction_id` is not null))))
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

CREATE TABLE IF NOT EXISTS `workspace_event_receipt` (
  `consumer` varchar(16) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  `event_key` varchar(128) CHARACTER SET ascii COLLATE ascii_general_ci NOT NULL,
  PRIMARY KEY (`consumer`,`event_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
