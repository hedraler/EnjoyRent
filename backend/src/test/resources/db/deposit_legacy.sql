-- 迁移测试专用：最小预约表及修改前的正式预约款表结构，不能随新库DDL一起升级。
CREATE TABLE booking (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_user_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(owner_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE deposit_transaction (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, booking_id BIGINT NOT NULL, kind VARCHAR(16) NOT NULL,
 operation_key VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 amount_fen BIGINT NOT NULL DEFAULT 5000, reason VARCHAR(500) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_deposit_operation(operation_key), UNIQUE KEY uk_deposit_kind(booking_id,kind),
 FOREIGN KEY(booking_id) REFERENCES booking(id), CHECK(amount_fen=5000),
 CHECK(kind IN ('PAY','REFUND','RENT_CREDIT','COMPENSATE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE deposit_entry (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, transaction_id BIGINT NOT NULL, account_code VARCHAR(80) NOT NULL,
 delta_fen BIGINT NOT NULL, FOREIGN KEY(transaction_id) REFERENCES deposit_transaction(id),
 UNIQUE KEY uk_deposit_entry(transaction_id,account_code), CHECK(delta_fen IN (-5000,5000))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TRIGGER deposit_transaction_no_update BEFORE UPDATE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';
CREATE TRIGGER deposit_transaction_no_delete BEFORE DELETE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';
CREATE TRIGGER deposit_entry_no_update BEFORE UPDATE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';
CREATE TRIGGER deposit_entry_no_delete BEFORE DELETE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';
