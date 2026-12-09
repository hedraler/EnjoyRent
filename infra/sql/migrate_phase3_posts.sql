-- 在已有 maintenance_gate、community_post 和 cooperation 的业务库执行一次，再开启三期写入。
ALTER TABLE community_post ADD COLUMN rank_version BIGINT NOT NULL DEFAULT 1;
ALTER TABLE cooperation ADD INDEX idx_cooperation_expiry(status,expires_at,id);
INSERT IGNORE INTO maintenance_gate(resource_name) VALUES ('community_post');
-- 所有自增写入在分配 ID 前共享锁住标记行，与核对任务的短事务互斥。
-- 显式导入旧编号时，先调用 PostIdBloom.pauseForImport()，导入提交后用原令牌恢复并重新核对。
CREATE TRIGGER trg_community_post_allocate BEFORE INSERT ON community_post FOR EACH ROW
SET NEW.rank_version = (SELECT NEW.rank_version FROM maintenance_gate WHERE resource_name='community_post' FOR SHARE);
