-- 老客户端和历史触达没有点击编号，允许多个 NULL。
-- 从已带编号的 MySQL 快照首次导入时，复制程序会先创建此列。
ALTER TABLE promotion_touch ADD COLUMN IF NOT EXISTS click_id varchar(36);
CREATE UNIQUE INDEX uq_touch_tenant_click ON promotion_touch(tenant_user_id, click_id);
