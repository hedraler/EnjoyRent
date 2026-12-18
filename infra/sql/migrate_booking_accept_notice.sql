-- 一期增量，仅用于已有 booking_outbox 的旧库。历史同步通知保持 NULL。
ALTER TABLE booking_outbox
    ADD COLUMN accept_notice_event_id BIGINT NULL,
    ADD COLUMN accept_notice_status VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD UNIQUE KEY uk_booking_accept_event (accept_notice_event_id),
    ADD KEY idx_booking_notice_pending (accept_notice_status, booking_id),
    ADD KEY idx_booking_timeout_pending (sent, booking_id),
    ADD CONSTRAINT fk_booking_accept_event FOREIGN KEY (accept_notice_event_id) REFERENCES operation_event(id),
    ADD CONSTRAINT ck_booking_accept_notice CHECK (
        (accept_notice_event_id IS NULL AND accept_notice_status IS NULL)
        OR (accept_notice_event_id IS NOT NULL AND accept_notice_status IS NOT NULL
            AND CAST(accept_notice_status AS BINARY) IN ('PENDING','SENT')));
