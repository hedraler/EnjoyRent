CREATE TABLE IF NOT EXISTS event_receipt (
    source varchar(16) CHARACTER SET ascii NOT NULL,
    event_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type varchar(64) CHARACTER SET ascii NOT NULL,
    event_time timestamp(3) NOT NULL,
    processed_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY(source,event_id),
    KEY idx_processed(processed_at)
);
CREATE TABLE IF NOT EXISTS fact_version (
    object_kind varchar(32) CHARACTER SET ascii NOT NULL,
    object_key varchar(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision bigint NOT NULL,
    PRIMARY KEY(object_kind,object_key)
);
CREATE TABLE IF NOT EXISTS fact_trace (
    event_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    request_id varchar(64) CHARACTER SET ascii NOT NULL,
    KEY idx_fact_request(request_id)
);
