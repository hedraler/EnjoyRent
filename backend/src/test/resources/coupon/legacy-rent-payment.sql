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
