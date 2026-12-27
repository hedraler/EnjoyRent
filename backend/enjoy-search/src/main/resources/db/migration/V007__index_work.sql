CREATE TABLE IF NOT EXISTS index_work (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    source VARCHAR(16) CHARACTER SET ascii NOT NULL,
    event_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind VARCHAR(16) CHARACTER SET ascii NOT NULL,
    generation VARCHAR(64) CHARACTER SET ascii NOT NULL,
    object_id BIGINT NOT NULL,
    min_version BIGINT NOT NULL,
    first_seen TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    available_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    token BIGINT NOT NULL DEFAULT 0,
    failures INT NOT NULL DEFAULT 0,
    UNIQUE KEY uq_index_work(source,event_id,kind,generation),
    KEY ix_index_work_due(available_at,id),
    KEY ix_index_work_generation(generation,id)
);
