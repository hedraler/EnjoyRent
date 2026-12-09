-- MySQL 8. Install once after conversation scopes and phase 3, before enabling phase 4 producers.
ALTER TABLE notification ADD source_message_id BIGINT NULL,
  ADD UNIQUE KEY uk_chat_message_notice(user_id,subject_type,source_message_id);
ALTER TABLE consultation_message ADD async_notice BOOLEAN NOT NULL DEFAULT FALSE,
  ADD KEY idx_chat_pending(conversation_id,async_notice,id);
CREATE TABLE chat_read_cursor (
  conversation_id BIGINT NOT NULL, user_id BIGINT NOT NULL, message_id BIGINT NOT NULL, read_at TIMESTAMP(3) NOT NULL,
  PRIMARY KEY(conversation_id,user_id), FOREIGN KEY(conversation_id) REFERENCES conversation(id),
  FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB;
CREATE TABLE business_notice_entry (
  notice_id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL,
  audience ENUM('TENANT','OWNER','CREATOR','OWNER_HINT') NOT NULL,
  title VARCHAR(200) NOT NULL, subject_type VARCHAR(32) NOT NULL, subject_id BIGINT NOT NULL, read_at TIMESTAMP(3) NULL,
  display_title VARCHAR(200) NOT NULL DEFAULT '', display_intro TEXT,
  action VARCHAR(64), booking_id BIGINT, contract_id BIGINT, home_title TEXT, created_at TIMESTAMP(3) NOT NULL,
  KEY idx_inbox_user(user_id,created_at DESC,notice_id DESC),
  KEY idx_inbox_unread(user_id,read_at,created_at DESC,notice_id DESC),
  KEY idx_inbox_workspace(user_id,audience,created_at DESC,notice_id DESC),
  FOREIGN KEY(notice_id) REFERENCES notification(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Keep the words shown at delivery time even if templates or business records change later.
CREATE TABLE business_notice_wording (
  subject_type VARCHAR(32) NOT NULL, action VARCHAR(64) NOT NULL, title VARCHAR(200) NOT NULL, intro_subject VARCHAR(64) NOT NULL,
  PRIMARY KEY(subject_type,action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
INSERT INTO business_notice_wording VALUES
 ('BOOKING','ACCEPT','看房预约已确认','预约成功提示'),('BOOKING','PAYMENT_TIMEOUT','看房预约已超时关闭','预约关闭提示'),
 ('BOOKING','CANCEL','看房预约已取消','预约取消提示'),('BOOKING','VERIFY_ARRIVAL','看房到场已核验','到场确认消息'),
 ('CONTRACT','INVITE','收到租赁合同签署邀请','合同签署邀请'),('CONTRACT','ACTIVATE','租赁成交已确认','成交消息'),
 ('INTENT','APPROVE','租赁成交已确认','成交消息'),('CONTRACT','END_DUE','合同租期已结束','租期结束提醒'),
 ('RENT_BILL','DUE','本期租金已到付款日','租金缴纳提醒'),('INTENT','CREATE','收到租赁成交意向','成交意向提示'),
 ('INTENT','CANCEL','租赁意向已取消','意向取消提示');
CREATE TRIGGER format_business_notice BEFORE INSERT ON business_notice_entry FOR EACH ROW
SET NEW.display_title=CASE NEW.audience WHEN 'OWNER_HINT' THEN '房东工作台收到一条私信'
      WHEN 'OWNER' THEN '来自【房东工作台】的业务消息提示' WHEN 'CREATOR' THEN '来自【创作者工作台】的业务消息提示'
      ELSE COALESCE((SELECT w.title FROM business_notice_wording w WHERE w.subject_type=NEW.subject_type AND w.action=NEW.action),NEW.title) END,
    NEW.display_intro=CASE NEW.audience WHEN 'OWNER_HINT' THEN '请前往【房东工作台】查看私信'
      WHEN 'OWNER' THEN '请前往【房东工作台】进行查看' WHEN 'CREATOR' THEN '请前往【创作者工作台】进行查看'
      ELSE CONCAT(IF(COALESCE(TRIM(NEW.home_title),'')='','您有一条',CONCAT('您有来自【',NEW.home_title,'】的')),
        COALESCE((SELECT w.intro_subject FROM business_notice_wording w WHERE w.subject_type=NEW.subject_type AND w.action=NEW.action),
        CASE NEW.subject_type WHEN 'BOOKING' THEN '预约进度提醒' WHEN 'RENT_BILL' THEN '账单进度提醒'
        WHEN 'CONTRACT' THEN '合同进度提醒' ELSE '成交意向提醒' END)) END;
-- Capture every writer, including older application instances, before filling historical pages.
CREATE TRIGGER capture_business_notice AFTER INSERT ON notification FOR EACH ROW
INSERT INTO business_notice_entry(notice_id,user_id,audience,action,booking_id,contract_id,home_title,created_at,title,subject_type,subject_id,read_at)
SELECT NEW.id,NEW.user_id,
       CASE WHEN NEW.subject_type='OWNER_CHAT_HINT' THEN 'OWNER_HINT'
            WHEN NEW.user_id=b.tenant_user_id THEN 'TENANT'
            WHEN NEW.user_id IN(co.creator_user_id,rw.creator_user_id) THEN 'CREATOR' ELSE 'OWNER' END,
       e.action,COALESCE(b.id,rw.booking_id),c.id,
       CASE WHEN NEW.user_id=b.tenant_user_id THEN JSON_UNQUOTE(JSON_EXTRACT(b.property_snapshot_json,'$.input.title')) END,
       NEW.created_at,NEW.title,NEW.subject_type,NEW.subject_id,NEW.read_at
FROM (SELECT 1) seed
LEFT JOIN rent_bill rb ON NEW.subject_type='RENT_BILL' AND rb.id=NEW.subject_id
LEFT JOIN lease_contract c ON c.id=CASE WHEN NEW.subject_type='CONTRACT' THEN NEW.subject_id ELSE rb.contract_id END
LEFT JOIN lease_intent i ON i.id=CASE WHEN NEW.subject_type='INTENT' THEN NEW.subject_id ELSE c.intent_id END
LEFT JOIN booking b ON b.id=CASE WHEN NEW.subject_type='BOOKING' THEN NEW.subject_id ELSE i.booking_id END
LEFT JOIN cooperation co ON NEW.subject_type='COOPERATION' AND co.id=NEW.subject_id
LEFT JOIN reward_claim rw ON NEW.subject_type='REWARD' AND rw.id=NEW.subject_id
LEFT JOIN operation_event e ON e.id=NEW.event_id AND e.subject_type=NEW.subject_type AND e.subject_id=NEW.subject_id
WHERE (NEW.subject_type='OWNER_CHAT_HINT' OR NEW.user_id IN(b.owner_user_id,b.tenant_user_id,co.owner_user_id,co.creator_user_id,rw.owner_user_id,rw.creator_user_id));
CREATE TRIGGER sync_business_notice_read AFTER UPDATE ON notification FOR EACH ROW
UPDATE business_notice_entry SET read_at=NEW.read_at WHERE notice_id=NEW.id AND NOT (read_at <=> NEW.read_at);
-- The application fills historical rows in bounded primary-key batches.
CREATE VIEW business_notice_backfill AS
SELECT n.id notice_id,n.user_id,
       CASE WHEN n.subject_type='OWNER_CHAT_HINT' THEN 'OWNER_HINT'
            WHEN n.user_id=b.tenant_user_id THEN 'TENANT'
            WHEN n.user_id IN(co.creator_user_id,rw.creator_user_id) THEN 'CREATOR' ELSE 'OWNER' END audience,
       e.action,COALESCE(b.id,rw.booking_id) booking_id,c.id contract_id,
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
WHERE (n.subject_type='OWNER_CHAT_HINT' OR n.user_id IN(b.owner_user_id,b.tenant_user_id,co.owner_user_id,co.creator_user_id,rw.owner_user_id,rw.creator_user_id));
CREATE TABLE owner_booking_summary (
  booking_id BIGINT PRIMARY KEY,owner_user_id BIGINT NOT NULL,status VARCHAR(24) NOT NULL,version BIGINT NOT NULL,
  KEY idx_owner_visit_status(owner_user_id,status,booking_id)
) ENGINE=InnoDB;
CREATE TABLE owner_contract_summary (
  contract_id BIGINT PRIMARY KEY,owner_user_id BIGINT NOT NULL,pending_bills INT NOT NULL,pending_fen BIGINT NOT NULL,
  KEY idx_owner_bills(owner_user_id)
) ENGINE=InnoDB;
CREATE TABLE creator_reward_summary (
  reward_id BIGINT PRIMARY KEY,creator_user_id BIGINT NOT NULL,net_fen BIGINT NOT NULL,KEY idx_creator_net(creator_user_id)
) ENGINE=InnoDB;
CREATE TABLE workspace_event_receipt (
  consumer VARCHAR(16) CHARACTER SET ascii NOT NULL,event_key VARCHAR(128) CHARACTER SET ascii NOT NULL,
  PRIMARY KEY(consumer,event_key)
) ENGINE=InnoDB;
CREATE TABLE notice_backfill_progress (
  singleton TINYINT PRIMARY KEY, last_id BIGINT NOT NULL, upper_id BIGINT NOT NULL, CHECK(singleton=1)
) ENGINE=InnoDB;
INSERT INTO notice_backfill_progress SELECT 1,0,COALESCE(MAX(id),0) FROM notification;
-- Initial projections are absolute. Run the seed with transaction writers quiesced at producer cutover.
INSERT INTO owner_booking_summary SELECT id,owner_user_id,status,version FROM booking;
INSERT INTO owner_contract_summary
SELECT c.id,c.owner_user_id,COUNT(b.id),COALESCE(SUM(b.amount_fen),0)
FROM lease_contract c LEFT JOIN rent_bill b ON b.contract_id=c.id AND b.status='PENDING'
WHERE c.status IN ('ACTIVE','ENDED') GROUP BY c.id,c.owner_user_id;
INSERT INTO creator_reward_summary
SELECT r.id,r.creator_user_id,IF(r.status='SETTLED' AND v.reward_id IS NULL,r.net_fen,0)
FROM reward_claim r LEFT JOIN reward_reversal v ON v.reward_id=r.id;
