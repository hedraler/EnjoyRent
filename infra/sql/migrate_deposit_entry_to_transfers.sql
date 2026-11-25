-- MySQL 8.4：将两条正负预约款分录迁移为一条资金流向记录。
-- 先备份并暂停全部预约款写入，在同一连接显式执行：
-- SET @deposit_entry_migration_writes_paused = 1;
-- 然后执行本文件。禁止使用 mysql --force；遇到任何错误必须停止，保持停写并检查现场。
-- 不是可重复执行的脚本；已有新表、归档表或中间表时拒绝继续，不自动清理历史数据。
-- 旧表及其禁止改删触发器保留为 deposit_entry_legacy。
DELIMITER $$

CREATE PROCEDURE migrate_deposit_entry_to_transfers()
BEGIN
    IF DATABASE() IS NULL OR COALESCE(@deposit_entry_migration_writes_paused,0) <> 1 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Select database, back up and pause deposit writes before migration';
    END IF;
    IF (SELECT COUNT(*) FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='deposit_entry'
        AND column_name IN ('id','transaction_id','account_code','delta_fen')) <> 4
        OR (SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema=DATABASE() AND table_name='deposit_entry') <> 4 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Expected original deposit_entry schema';
    END IF;
    IF EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE()
        AND table_name IN ('deposit_entry_legacy','deposit_entry_new')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Archive or staging table already exists; inspect before retrying';
    END IF;
    IF (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()
        AND event_object_table IN ('deposit_entry','deposit_transaction')
        AND action_timing='BEFORE' AND event_manipulation IN ('UPDATE','DELETE')) <> 4 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Expected append-only ledger triggers';
    END IF;
    IF EXISTS(SELECT 1 FROM deposit_entry e LEFT JOIN deposit_transaction t ON t.id=e.transaction_id WHERE t.id IS NULL)
        OR EXISTS(SELECT 1 FROM deposit_transaction t LEFT JOIN booking b ON b.id=t.booking_id
            WHERE b.id IS NULL OR b.tenant_user_id<=0 OR b.owner_user_id<=0 OR t.amount_fen<>5000
            OR BINARY t.kind NOT IN ('PAY','REFUND','RENT_CREDIT','COMPENSATE')) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Orphan ledger row or invalid transaction';
    END IF;
    IF EXISTS(
        SELECT t.id FROM deposit_transaction t JOIN booking b ON b.id=t.booking_id
        LEFT JOIN deposit_entry e ON e.transaction_id=t.id
        GROUP BY t.id,t.kind,t.booking_id,b.tenant_user_id,b.owner_user_id
        HAVING COUNT(e.id)<>2 OR SUM(e.delta_fen)<>0
        OR SUM(e.delta_fen=-5000 AND BINARY e.account_code=BINARY
            CASE WHEN t.kind='PAY' THEN 'SIMULATION' ELSE CONCAT('ESCROW:',t.booking_id) END)<>1
        OR SUM(e.delta_fen=5000 AND BINARY e.account_code=BINARY
            CASE t.kind WHEN 'PAY' THEN CONCAT('ESCROW:',t.booking_id)
                WHEN 'REFUND' THEN CONCAT('TENANT:',b.tenant_user_id)
                WHEN 'RENT_CREDIT' THEN CONCAT('RENT:',t.booking_id)
                WHEN 'COMPENSATE' THEN CONCAT('OWNER:',b.owner_user_id) END)<>1
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Legacy entries must be an exact balanced pair with expected accounts';
    END IF;

    -- 以上验证通过之前不改变任何账本表。以下 DDL 会隐式提交，失败后必须保持停写。
    ALTER TABLE deposit_transaction
        MODIFY kind ENUM('PAY','REFUND','RENT_CREDIT','COMPENSATE') CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
        ADD UNIQUE KEY uk_deposit_transaction_kind(id,kind);
    CREATE TABLE deposit_entry_new (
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

    -- 新记录沿用旧负向分录的ID。模拟支付的来源转换为该预约的真实租客ID，原始语义保留在归档表。
    INSERT INTO deposit_entry_new(id,transaction_id,from_id,to_id,kind,amount_fen)
    SELECT e.id,t.id,
        CASE WHEN t.kind='PAY' THEN CAST(b.tenant_user_id AS CHAR) ELSE 'PLATFORM_ESCROW' END,
        CASE t.kind WHEN 'PAY' THEN 'PLATFORM_ESCROW' WHEN 'REFUND' THEN CAST(b.tenant_user_id AS CHAR)
            ELSE CAST(b.owner_user_id AS CHAR) END,
        t.kind,t.amount_fen
    FROM deposit_transaction t JOIN booking b ON b.id=t.booking_id
    JOIN deposit_entry e ON e.transaction_id=t.id AND e.delta_fen=-5000;

    IF (SELECT COUNT(*) FROM deposit_entry_new) <> (SELECT COUNT(*) FROM deposit_transaction)
        OR (SELECT COUNT(*) FROM deposit_entry) <> 2*(SELECT COUNT(*) FROM deposit_entry_new)
        OR EXISTS(SELECT 1 FROM deposit_entry_new e JOIN deposit_transaction t ON t.id=e.transaction_id
            JOIN booking b ON b.id=t.booking_id
            WHERE e.kind<>t.kind OR e.amount_fen<>t.amount_fen
            OR e.from_id<>CASE WHEN t.kind='PAY' THEN CAST(b.tenant_user_id AS CHAR) ELSE 'PLATFORM_ESCROW' END
            OR e.to_id<>CASE t.kind WHEN 'PAY' THEN 'PLATFORM_ESCROW' WHEN 'REFUND' THEN CAST(b.tenant_user_id AS CHAR)
                ELSE CAST(b.owner_user_id AS CHAR) END) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Transfer verification failed; original table has not been switched';
    END IF;
END$$

CALL migrate_deposit_entry_to_transfers()$$

-- 在切换前给新表建立保护，原表触发器随归档表保留。
CREATE TRIGGER deposit_entry_transfer_no_update BEFORE UPDATE ON deposit_entry_new FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transfers are append only'$$
CREATE TRIGGER deposit_entry_transfer_no_delete BEFORE DELETE ON deposit_entry_new FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transfers are append only'$$

RENAME TABLE deposit_entry TO deposit_entry_legacy, deposit_entry_new TO deposit_entry$$
DROP PROCEDURE migrate_deposit_entry_to_transfers$$
SET @deposit_entry_migration_writes_paused = NULL$$
SELECT (SELECT COUNT(*) FROM deposit_transaction) AS transaction_count,
    (SELECT COUNT(*) FROM deposit_entry) AS transfer_count,
    (SELECT COUNT(*) FROM deposit_entry_legacy) AS legacy_entry_count$$

DELIMITER ;
