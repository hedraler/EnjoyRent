CREATE FUNCTION reject_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME USING ERRCODE='23514';
END $$;

CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE FUNCTION format_business_notice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.display_title := CASE NEW.audience WHEN 'OWNER_HINT' THEN '房东工作台收到一条私信'
      WHEN 'OWNER' THEN '来自【房东工作台】的业务消息提示' WHEN 'CREATOR' THEN '来自【创作者工作台】的业务消息提示'
      ELSE COALESCE((SELECT w.title FROM business_notice_wording w WHERE w.subject_type=NEW.subject_type AND w.action=NEW.action),NEW.title) END;
    NEW.display_intro := CASE NEW.audience WHEN 'OWNER_HINT' THEN '请前往【房东工作台】查看私信'
      WHEN 'OWNER' THEN '请前往【房东工作台】进行查看' WHEN 'CREATOR' THEN '请前往【创作者工作台】进行查看'
      ELSE CONCAT(CASE WHEN COALESCE(TRIM(NEW.home_title),'')='' THEN '您有一条' ELSE CONCAT('您有来自【',NEW.home_title,'】的') END,
        COALESCE((SELECT w.intro_subject FROM business_notice_wording w WHERE w.subject_type=NEW.subject_type AND w.action=NEW.action),
        CASE NEW.subject_type WHEN 'BOOKING' THEN '预约进度提醒' WHEN 'RENT_BILL' THEN '账单进度提醒'
        WHEN 'CONTRACT' THEN '合同进度提醒' ELSE '成交意向提醒' END)) END;
    RETURN NEW;
END $$;
CREATE TRIGGER format_business_notice BEFORE INSERT ON business_notice_entry
    FOR EACH ROW EXECUTE FUNCTION format_business_notice();

CREATE FUNCTION sync_business_notice_read() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE business_notice_entry SET read_at=NEW.read_at WHERE notice_id=NEW.id AND read_at IS DISTINCT FROM NEW.read_at;
    RETURN NEW;
END $$;
CREATE TRIGGER sync_business_notice_read AFTER UPDATE ON notification
    FOR EACH ROW EXECUTE FUNCTION sync_business_notice_read();
