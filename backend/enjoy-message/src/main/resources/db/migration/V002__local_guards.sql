SET NAMES utf8mb4;

CREATE TRIGGER IF NOT EXISTS operation_event_no_update BEFORE UPDATE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_delete BEFORE DELETE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS format_business_notice BEFORE INSERT ON business_notice_entry FOR EACH ROW
SET NEW.display_title=CASE NEW.audience WHEN 'OWNER_HINT' THEN '房东工作台收到一条私信'
      WHEN 'OWNER' THEN '来自【房东工作台】的业务消息提示' WHEN 'CREATOR' THEN '来自【创作者工作台】的业务消息提示'
      ELSE COALESCE((SELECT w.title FROM business_notice_wording w WHERE w.subject_type=NEW.subject_type AND w.action=NEW.action),NEW.title) END,
    NEW.display_intro=CASE NEW.audience WHEN 'OWNER_HINT' THEN '请前往【房东工作台】查看私信'
      WHEN 'OWNER' THEN '请前往【房东工作台】进行查看' WHEN 'CREATOR' THEN '请前往【创作者工作台】进行查看'
      ELSE CONCAT(IF(COALESCE(TRIM(NEW.home_title),'')='','您有一条',CONCAT('您有来自【',NEW.home_title,'】的')),
        COALESCE((SELECT w.intro_subject FROM business_notice_wording w WHERE w.subject_type=NEW.subject_type AND w.action=NEW.action),
        CASE NEW.subject_type WHEN 'BOOKING' THEN '预约进度提醒' WHEN 'RENT_BILL' THEN '账单进度提醒'
        WHEN 'CONTRACT' THEN '合同进度提醒' ELSE '成交意向提醒' END)) END;

CREATE TRIGGER IF NOT EXISTS sync_business_notice_read AFTER UPDATE ON notification FOR EACH ROW
UPDATE business_notice_entry SET read_at=NEW.read_at WHERE notice_id=NEW.id AND NOT (read_at <=> NEW.read_at);
