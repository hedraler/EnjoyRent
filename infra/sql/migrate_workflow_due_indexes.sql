-- 到期补查在现有业务表上分页。MySQL 8.4，可在已有索引的环境重复执行。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
    AND table_name='booking' AND index_name='idx_booking_arrived_refund'),
    'SELECT 1','ALTER TABLE booking ADD INDEX idx_booking_arrived_refund(status,arrived_at,id)');
PREPARE due_index FROM @ddl;
EXECUTE due_index;
DEALLOCATE PREPARE due_index;

SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE()
    AND table_name='rent_bill' AND index_name='idx_rent_unnotified_due'),
    'SELECT 1','ALTER TABLE rent_bill ADD INDEX idx_rent_unnotified_due(status,notified_at,due_at,id)');
PREPARE due_index FROM @ddl;
EXECUTE due_index;
DEALLOCATE PREPARE due_index;
