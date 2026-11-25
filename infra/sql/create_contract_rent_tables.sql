-- MySQL 8.4；在账号、房源、预约款新版及运营表之后显式执行。租金付款仅模拟，不进入推广钱包。
SET SESSION time_zone = '+00:00';
CREATE TABLE lease_contract (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, intent_id BIGINT NOT NULL, unit_id BIGINT NOT NULL,
 owner_user_id BIGINT NOT NULL, tenant_user_id BIGINT NOT NULL,
 owner_username VARCHAR(32) NOT NULL, tenant_username VARCHAR(32) NOT NULL,
 monthly_rent_fen BIGINT NOT NULL, start_date DATE NOT NULL, end_date DATE NOT NULL,
 term_months INT NOT NULL, payment_cycle_months INT NOT NULL,
 body_text TEXT NOT NULL, body_sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 status VARCHAR(24) NOT NULL DEFAULT 'PENDING_SIGNATURE', deadline TIMESTAMP(3) NOT NULL,
 owner_signed_at TIMESTAMP(3) NOT NULL, tenant_signed_at TIMESTAMP(3) NULL,
 tenant_signature VARCHAR(32) NULL, version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_contract_intent(intent_id), KEY idx_contract_tenant(tenant_user_id,id),
 KEY idx_contract_owner(owner_user_id,id), KEY idx_contract_end(status,end_date),
 FOREIGN KEY(intent_id) REFERENCES lease_intent(id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(tenant_user_id) REFERENCES app_user(id),
 CHECK(owner_user_id<>tenant_user_id), CHECK(monthly_rent_fen BETWEEN 1 AND 100000000),
 CHECK(term_months BETWEEN 1 AND 36), CHECK(payment_cycle_months IN (1,3,6,12)),
 CHECK(end_date>start_date), CHECK(version>=0),
 CHECK(status IN ('PENDING_SIGNATURE','SIGNED','ACTIVE','CANCELLED','EXPIRED','DISPUTED','ENDED')),
 CHECK((tenant_signed_at IS NULL AND tenant_signature IS NULL) OR (tenant_signed_at IS NOT NULL AND tenant_signature IS NOT NULL)),
 CHECK(status NOT IN ('SIGNED','ACTIVE','ENDED') OR tenant_signed_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE rent_bill (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, contract_id BIGINT NOT NULL, period_no INT NOT NULL,
 period_start DATE NOT NULL, period_end DATE NOT NULL, due_at TIMESTAMP(3) NOT NULL,
 amount_fen BIGINT NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
 paid_at TIMESTAMP(3) NULL, notified_at TIMESTAMP(3) NULL,
 UNIQUE KEY uk_rent_period(contract_id,period_no), KEY idx_rent_due(status,due_at,id),
 FOREIGN KEY(contract_id) REFERENCES lease_contract(id), CHECK(period_no BETWEEN 1 AND 36),
 CHECK(period_end>period_start), CHECK(amount_fen>0), CHECK(status IN ('PENDING','PAID','CANCELLED')),
 CHECK((status='PAID' AND paid_at IS NOT NULL) OR (status<>'PAID' AND paid_at IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE rent_payment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, bill_id BIGINT NOT NULL,
 tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 amount_fen BIGINT NOT NULL, credit_fen BIGINT NOT NULL DEFAULT 0, paid_fen BIGINT NOT NULL,
 deposit_transaction_id BIGINT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_rent_paid_bill(bill_id), UNIQUE KEY uk_rent_request(tenant_user_id,request_id),
 UNIQUE KEY uk_rent_deposit_credit(deposit_transaction_id),
 FOREIGN KEY(bill_id) REFERENCES rent_bill(id), FOREIGN KEY(tenant_user_id) REFERENCES app_user(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(deposit_transaction_id) REFERENCES deposit_transaction(id),
 CHECK(tenant_user_id<>owner_user_id), CHECK(amount_fen>0 AND paid_fen>=0 AND amount_fen=paid_fen+credit_fen),
 CHECK((credit_fen=0 AND deposit_transaction_id IS NULL) OR (credit_fen=5000 AND deposit_transaction_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TRIGGER rent_payment_no_update BEFORE UPDATE ON rent_payment FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rent payments are append only';
CREATE TRIGGER rent_payment_no_delete BEFORE DELETE ON rent_payment FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rent payments are append only';
