-- Apply once after create_domain_event_outbox.sql. Existing PropertyCreated rows keep their original sender.
ALTER TABLE domain_event_outbox
    ADD COLUMN delivery_channel VARCHAR(16) CHARACTER SET ascii NULL,
    ADD COLUMN deliver_at TIMESTAMP(3) NULL,
    ADD KEY idx_domain_due (status, delivery_channel, deliver_at, id);

-- Writers share this row only while tracking a rank rebuild. Its exclusive lock fences publication.
CREATE TABLE home_rank_build (
    singleton TINYINT PRIMARY KEY CHECK (singleton=1),
    generation CHAR(36) CHARACTER SET ascii NULL,
    published_generation CHAR(36) CHARACTER SET ascii NULL
) ENGINE=InnoDB;
INSERT INTO home_rank_build(singleton) VALUES(1);
CREATE TABLE home_rank_dirty (
    post_id BIGINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB;
