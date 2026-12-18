-- 房源创建事务写入事件。发送确认与布隆消费确认相互独立，重复投递沿用同一事件 ID。
CREATE TABLE IF NOT EXISTS domain_event_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    event_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(64) CHARACTER SET ascii NOT NULL,
    schema_version SMALLINT NOT NULL,
    aggregate_type VARCHAR(40) CHARACTER SET ascii NOT NULL,
    aggregate_id BIGINT NOT NULL,
    aggregate_version BIGINT NULL,
    occurred_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    payload_json JSON NOT NULL,
    status VARCHAR(12) CHARACTER SET ascii NOT NULL DEFAULT 'PENDING',
    sent_at TIMESTAMP(3) NULL,
    UNIQUE KEY uk_domain_event_id (event_id),
    KEY idx_domain_outbox_pending (event_type,status,id),
    CHECK ((status='PENDING' AND sent_at IS NULL) OR (status='SENT' AND sent_at IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
