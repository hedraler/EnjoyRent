-- 在已完成身份迁移的库中执行。旧版和新版后端可以在切换期间共用这些数据。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='conversation' AND column_name='merged_into_id'),
    'SELECT 1',
    'ALTER TABLE conversation ADD COLUMN merged_into_id BIGINT NULL,
     ADD CONSTRAINT fk_conversation_merge_target FOREIGN KEY(merged_into_id) REFERENCES conversation(id),
     ADD CONSTRAINT chk_conversation_merge_source CHECK(merged_into_id IS NULL OR legacy_only=TRUE)');
PREPARE chat_ddl FROM @ddl;
EXECUTE chat_ddl;
DEALLOCATE PREPARE chat_ddl;

START TRANSACTION;
SET @backfill = IF(EXISTS(SELECT 1 FROM information_schema.tables
    WHERE table_schema=DATABASE() AND table_name='conversation_legacy_map'),
    'UPDATE conversation c JOIN conversation_legacy_map m ON m.legacy_id=c.id
     SET c.merged_into_id=m.conversation_id
     WHERE m.resolution=''VERIFIED'' AND m.legacy_id<>m.conversation_id
       AND NOT (c.merged_into_id <=> m.conversation_id)',
    'SELECT 1');
PREPARE chat_backfill FROM @backfill;
EXECUTE chat_backfill;
DEALLOCATE PREPARE chat_backfill;
COMMIT;
