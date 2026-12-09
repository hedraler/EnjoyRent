-- Run once on the existing MySQL 8.4 schema before deploying the coupon application.
-- The original installation names the gross/paid/credit check rent_payment_chk_2.
-- No historical receipts are updated. The append-only triggers remain installed.
CREATE TABLE IF NOT EXISTS coupon_campaign (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, owner_user_id BIGINT NOT NULL, name VARCHAR(80) NOT NULL,
 threshold_fen BIGINT NOT NULL, discount_fen BIGINT NOT NULL, total INT NOT NULL, remaining INT NOT NULL,
 claim_start TIMESTAMP(3) NOT NULL, claim_end TIMESTAMP(3) NOT NULL, use_until TIMESTAMP(3) NOT NULL,
 status VARCHAR(12) NOT NULL DEFAULT 'DRAFT', version BIGINT NOT NULL DEFAULT 0, stopped_at TIMESTAMP(3) NULL,
 KEY idx_coupon_owner(owner_user_id,id), KEY idx_coupon_work(status,id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 CHECK(total>0 AND remaining BETWEEN 0 AND total), CHECK(threshold_fen>=0 AND discount_fen>0),
 CHECK(claim_start<claim_end AND claim_end<=use_until),
 CHECK(status IN ('DRAFT','PREPARING','OPEN','STOPPED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS coupon_claim (
 claim_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
 campaign_id BIGINT NOT NULL, tenant_user_id BIGINT NOT NULL, campaign_version BIGINT NOT NULL,
 accepted_at TIMESTAMP(3) NOT NULL, status VARCHAR(12) NOT NULL, coupon_id BIGINT NULL,
 reason VARCHAR(160) NULL, return_stock BOOLEAN NOT NULL DEFAULT FALSE,
 KEY idx_claim_tenant(campaign_id,tenant_user_id), FOREIGN KEY(campaign_id) REFERENCES coupon_campaign(id),
 CHECK(status IN ('PROCESSING','SUCCESS','FAILED')),
 CHECK((status='SUCCESS')=(coupon_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS user_coupon (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, claim_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 campaign_id BIGINT NOT NULL, tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 name VARCHAR(80) NOT NULL, threshold_fen BIGINT NOT NULL, discount_fen BIGINT NOT NULL,
 use_until TIMESTAMP(3) NOT NULL, issued_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 used_at TIMESTAMP(3) NULL,
 UNIQUE KEY uk_coupon_claim(claim_id), UNIQUE KEY uk_coupon_per_tenant(campaign_id,tenant_user_id),
 KEY idx_coupon_wallet(tenant_user_id,owner_user_id,used_at,use_until),
 FOREIGN KEY(claim_id) REFERENCES coupon_claim(claim_id), FOREIGN KEY(campaign_id) REFERENCES coupon_campaign(id),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(owner_user_id) REFERENCES app_user(id),
 CHECK(discount_fen>0 AND threshold_fen>=0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE rent_payment
 DROP CHECK rent_payment_chk_2,
 ADD COLUMN coupon_id BIGINT NULL, ADD COLUMN coupon_discount_fen BIGINT NOT NULL DEFAULT 0,
 ADD UNIQUE KEY uk_rent_coupon(coupon_id), ADD FOREIGN KEY(coupon_id) REFERENCES user_coupon(id),
 ADD CONSTRAINT ck_rent_coupon_total CHECK(amount_fen>0 AND paid_fen>=0 AND amount_fen=paid_fen+credit_fen+coupon_discount_fen),
 ADD CONSTRAINT ck_rent_coupon_amount CHECK((coupon_id IS NULL AND coupon_discount_fen=0) OR (coupon_id IS NOT NULL AND coupon_discount_fen>0));
