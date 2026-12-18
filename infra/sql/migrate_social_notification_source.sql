-- 三期旧库增量，启用互动通知消费前执行。历史记录的来源保持 NULL。
ALTER TABLE social_notification
    ADD COLUMN source_event_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uk_social_notification_source(recipient_user_id,source_event_id);
