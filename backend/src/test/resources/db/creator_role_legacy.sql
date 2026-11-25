-- MySQL 8.4；显式安装，禁止应用启动时自动迁移。
SET SESSION time_zone = '+00:00';
CREATE TABLE promoter_profile (
 user_id BIGINT PRIMARY KEY, display_name VARCHAR(40) NOT NULL, bio VARCHAR(500) NOT NULL,
 rules_version VARCHAR(24) NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE cooperation (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, unit_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 promoter_user_id BIGINT NOT NULL, arrival_fen BIGINT NOT NULL, deal_fen BIGINT NOT NULL,
 fee_per_mille INT NOT NULL DEFAULT 6, rules_version VARCHAR(24) NOT NULL,
 expires_at TIMESTAMP(3) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'PENDING', version BIGINT NOT NULL DEFAULT 0,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reason VARCHAR(500) NOT NULL DEFAULT '', accepted_at TIMESTAMP(3) NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 active_promoter BIGINT GENERATED ALWAYS AS(CASE WHEN status IN ('PENDING','ACTIVE') THEN promoter_user_id ELSE NULL END) STORED,
 UNIQUE KEY uk_cooperation_request(promoter_user_id,request_id), UNIQUE KEY uk_cooperation_open(unit_id,active_promoter),
 KEY idx_cooperation_owner(owner_user_id,id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(promoter_user_id) REFERENCES app_user(id),
 CHECK(owner_user_id<>promoter_user_id), CHECK(arrival_fen BETWEEN 0 AND 100000000 AND deal_fen BETWEEN 0 AND 100000000),
 CHECK(arrival_fen+deal_fen>0), CHECK(fee_per_mille=6), CHECK(status IN ('PENDING','ACTIVE','REJECTED','REVOKED','EXPIRED')),
 CHECK(version>=0), CHECK(status<>'ACTIVE' OR accepted_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE community_post (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, author_user_id BIGINT NOT NULL, title VARCHAR(100) NOT NULL,
 body TEXT NOT NULL, photo_ids_json JSON NOT NULL, cooperation_id BIGINT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PUBLIC', version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(author_user_id) REFERENCES app_user(id), FOREIGN KEY(cooperation_id) REFERENCES cooperation(id),
 KEY idx_post_public(status,id), KEY idx_post_author(author_user_id,id),
 CHECK(status IN ('PUBLIC','HIDDEN')), CHECK(JSON_LENGTH(photo_ids_json)<=9)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE promotion_touch (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 cooperation_id BIGINT NOT NULL, unit_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id),
 FOREIGN KEY(cooperation_id) REFERENCES cooperation(id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 KEY idx_touch_source(tenant_user_id,unit_id,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE operation_event (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, actor_user_id BIGINT NULL, actor_kind VARCHAR(16) NOT NULL, subject_type VARCHAR(32) NOT NULL,
 subject_id BIGINT NOT NULL, action VARCHAR(40) NOT NULL, detail VARCHAR(1000) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(actor_user_id) REFERENCES app_user(id), KEY idx_event_subject(subject_type,subject_id,id),
 CHECK((actor_kind='USER' AND actor_user_id IS NOT NULL) OR (actor_kind='SYSTEM' AND actor_user_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- MySQL 8.4；预约款独立于推广资金，所有付款均为模拟。
SET SESSION time_zone = '+00:00';
CREATE TABLE booking (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, unit_id BIGINT NOT NULL, property_id BIGINT NOT NULL,
 tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL, verified_owner_id BIGINT NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL, starts_at TIMESTAMP(3) NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'REQUESTED', version BIGINT NOT NULL DEFAULT 0,
 property_snapshot_json JSON NOT NULL, source_json JSON NULL, arrival_reservation_id BIGINT NULL,
 payment_deadline TIMESTAMP(3) NULL, arrived_at TIMESTAMP(3) NULL,
 arrival_code_hash CHAR(64) NULL, code_expires_at TIMESTAMP(3) NULL,
 review_reason VARCHAR(1000) NOT NULL DEFAULT '', no_show_reported_at TIMESTAMP(3) NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_booking_request(tenant_user_id,request_id), KEY idx_booking_tenant(tenant_user_id,id),
 KEY idx_booking_owner(owner_user_id,id), KEY idx_booking_due(status,payment_deadline),
 KEY idx_booking_attribution(tenant_user_id,unit_id,status,created_at,id),
 FOREIGN KEY(unit_id) REFERENCES rental_unit(id), FOREIGN KEY(property_id) REFERENCES rental_property(id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 FOREIGN KEY(verified_owner_id) REFERENCES verified_owner(id), FOREIGN KEY(arrival_reservation_id) REFERENCES wallet_reservation(id),
 CHECK(tenant_user_id<>owner_user_id), CHECK(status IN ('REQUESTED','ACCEPTED','PAID','ARRIVED','CANCELLED','EXPIRED','REVIEW','NO_SHOW')),
 CHECK(version>=0), CHECK(status<>'ACCEPTED' OR payment_deadline IS NOT NULL), CHECK(status<>'ARRIVED' OR arrived_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE booking_payment (
 booking_id BIGINT PRIMARY KEY, amount_fen BIGINT NOT NULL DEFAULT 5000, status VARCHAR(16) NOT NULL,
 paid_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3), disposed_at TIMESTAMP(3) NULL,
 FOREIGN KEY(booking_id) REFERENCES booking(id), CHECK(amount_fen=5000),
 CHECK(status IN ('PAID','REFUNDED','RENT_CREDIT','COMPENSATED')),
 CHECK((status='PAID' AND disposed_at IS NULL) OR (status<>'PAID' AND disposed_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE deposit_transaction (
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
CREATE TABLE deposit_entry (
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
CREATE TABLE attendance_window (
 tenant_user_id BIGINT NOT NULL, verified_owner_id BIGINT NOT NULL, window_started_at TIMESTAMP(3) NOT NULL,
 first_booking_id BIGINT NOT NULL, PRIMARY KEY(tenant_user_id,verified_owner_id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(verified_owner_id) REFERENCES verified_owner(id),
 FOREIGN KEY(first_booking_id) REFERENCES booking(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE lease_intent (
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
CREATE TABLE reward_claim (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, booking_id BIGINT NOT NULL, intent_id BIGINT NULL,
 kind VARCHAR(24) NOT NULL, owner_user_id BIGINT NOT NULL, promoter_user_id BIGINT NOT NULL,
 reservation_id BIGINT NOT NULL, gross_fen BIGINT NOT NULL, fee_fen BIGINT NOT NULL, net_fen BIGINT NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'WAITING', eligible_at TIMESTAMP(3) NOT NULL,
 reason VARCHAR(1000) NOT NULL DEFAULT '', settled_at TIMESTAMP(3) NULL,
 UNIQUE KEY uk_reward_reservation(reservation_id), UNIQUE KEY uk_reward_booking(booking_id,kind),
 FOREIGN KEY(booking_id) REFERENCES booking(id), FOREIGN KEY(intent_id) REFERENCES lease_intent(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(promoter_user_id) REFERENCES app_user(id),
 FOREIGN KEY(reservation_id) REFERENCES wallet_reservation(id), KEY idx_reward_due(status,eligible_at),
 CHECK(kind IN ('ARRIVAL_REWARD','DEAL_REWARD')), CHECK(gross_fen>0 AND gross_fen=fee_fen+net_fen AND fee_fen>=0 AND net_fen>=0),
 CHECK(status IN ('WAITING','DISPUTED','SETTLED','REJECTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE booking_outbox (
 booking_id BIGINT PRIMARY KEY, deliver_at TIMESTAMP(3) NOT NULL, sent BOOLEAN NOT NULL DEFAULT FALSE,
 attempts INT NOT NULL DEFAULT 0, sent_at TIMESTAMP(3) NULL,
 FOREIGN KEY(booking_id) REFERENCES booking(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TRIGGER deposit_transaction_no_update BEFORE UPDATE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';
CREATE TRIGGER deposit_transaction_no_delete BEFORE DELETE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';
CREATE TRIGGER deposit_entry_no_update BEFORE UPDATE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';
CREATE TRIGGER deposit_entry_no_delete BEFORE DELETE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';
