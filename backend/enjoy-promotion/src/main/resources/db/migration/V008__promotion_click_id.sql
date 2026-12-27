-- 老客户端和历史触达没有点击编号，允许多个 NULL。
ALTER TABLE promotion_touch
    ADD COLUMN click_id VARCHAR(36) CHARACTER SET ascii NULL,
    ADD UNIQUE INDEX uq_touch_tenant_click (tenant_user_id, click_id);
