-- MySQL 8.4. Apply after migrate_phase4.sql. Do not reset the historical inbox cursor.
-- Existing snapshots, user wording customizations and read timestamps are preserved.
SET NAMES utf8mb4;
INSERT INTO business_notice_wording(subject_type,action,title,intro_subject) VALUES
 ('BOOKING','RESCHEDULE_REQUEST','有新的看房改约提议','改约提议'),
 ('BOOKING','RESCHEDULE_ACCEPTED','看房改约已确认','改约结果'),
 ('BOOKING','RESCHEDULE_REJECTED','看房改约未通过','改约结果'),
 ('BOOKING','RESCHEDULE_WITHDRAWN','看房改约提议已撤回','改约结果'),
 ('CASE','RESOLVE','举报与申诉已有处理结论','举报与申诉处理结果')
ON DUPLICATE KEY UPDATE title=business_notice_wording.title;

-- Older applications write only notification. Never copy the complaint, resolution or files.
CREATE TRIGGER IF NOT EXISTS capture_closed_case_notice AFTER INSERT ON notification
FOR EACH ROW FOLLOWS capture_business_notice
INSERT INTO business_notice_entry(notice_id,user_id,audience,action,created_at,title,subject_type,subject_id,read_at)
SELECT NEW.id,NEW.user_id,'TENANT','RESOLVE',NEW.created_at,NEW.title,NEW.subject_type,NEW.subject_id,NEW.read_at
FROM support_case sc
WHERE NEW.subject_type='CASE' AND sc.id=NEW.subject_id
  AND sc.reporter_user_id=NEW.user_id AND sc.status='CLOSED';

-- Preserve the existing view columns and non-CASE routing for old readers.
CREATE OR REPLACE VIEW business_notice_backfill AS
SELECT n.id notice_id,n.user_id,
       CASE WHEN n.subject_type='OWNER_CHAT_HINT' THEN 'OWNER_HINT'
            WHEN sc.id IS NOT NULL OR n.user_id=b.tenant_user_id THEN 'TENANT'
            WHEN n.user_id IN(co.creator_user_id,rw.creator_user_id) THEN 'CREATOR' ELSE 'OWNER' END audience,
       CASE WHEN sc.id IS NOT NULL THEN 'RESOLVE' ELSE e.action END action,
       COALESCE(b.id,rw.booking_id) booking_id,c.id contract_id,
       CASE WHEN n.user_id=b.tenant_user_id THEN JSON_UNQUOTE(JSON_EXTRACT(b.property_snapshot_json,'$.input.title')) END home_title,
       n.created_at,n.title,n.subject_type,n.subject_id,n.read_at
FROM notification n
LEFT JOIN rent_bill rb ON n.subject_type='RENT_BILL' AND rb.id=n.subject_id
LEFT JOIN lease_contract c ON c.id=CASE WHEN n.subject_type='CONTRACT' THEN n.subject_id ELSE rb.contract_id END
LEFT JOIN lease_intent i ON i.id=CASE WHEN n.subject_type='INTENT' THEN n.subject_id ELSE c.intent_id END
LEFT JOIN booking b ON b.id=CASE WHEN n.subject_type='BOOKING' THEN n.subject_id ELSE i.booking_id END
LEFT JOIN cooperation co ON n.subject_type='COOPERATION' AND co.id=n.subject_id
LEFT JOIN reward_claim rw ON n.subject_type='REWARD' AND rw.id=n.subject_id
LEFT JOIN operation_event e ON e.id=n.event_id AND e.subject_type=n.subject_type AND e.subject_id=n.subject_id
LEFT JOIN support_case sc ON n.subject_type='CASE' AND sc.id=n.subject_id
     AND sc.reporter_user_id=n.user_id AND sc.status='CLOSED'
WHERE sc.id IS NOT NULL OR n.subject_type='OWNER_CHAT_HINT'
   OR n.user_id IN(b.owner_user_id,b.tenant_user_id,co.owner_user_id,co.creator_user_id,rw.owner_user_id,rw.creator_user_id);

-- The existing chat key ends in source_message_id. Case lookup needs the ticket subject_id.
SET @case_index_ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics
    WHERE table_schema=DATABASE() AND table_name='notification' AND index_name='idx_case_recipient'),
    'SELECT 1','ALTER TABLE notification ADD INDEX idx_case_recipient(user_id,subject_type,subject_id), ALGORITHM=INPLACE, LOCK=NONE');
PREPARE case_index FROM @case_index_ddl;
EXECUTE case_index;
DEALLOCATE PREPARE case_index;

-- A previous application may have advanced notice_backfill_progress past a CASE.
-- Lock the original notification while capturing read_at. Both Java and SQL may retry.
INSERT INTO business_notice_entry(notice_id,user_id,audience,action,created_at,title,subject_type,subject_id,read_at)
SELECT n.id,n.user_id,'TENANT','RESOLVE',n.created_at,n.title,n.subject_type,n.subject_id,n.read_at
FROM support_case sc
JOIN notification n ON n.user_id=sc.reporter_user_id AND n.subject_type='CASE' AND n.subject_id=sc.id
WHERE sc.status='CLOSED'
FOR SHARE OF n
ON DUPLICATE KEY UPDATE notice_id=business_notice_entry.notice_id;
