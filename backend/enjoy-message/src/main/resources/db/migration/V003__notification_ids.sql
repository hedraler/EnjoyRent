CREATE TABLE IF NOT EXISTS notification_identity (
    id bigint NOT NULL AUTO_INCREMENT PRIMARY KEY,
    recipient_user_id bigint NOT NULL,
    source_event_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_recipient_source(recipient_user_id,source_event_id)
) ENGINE=InnoDB;
