CREATE TABLE IF NOT EXISTS index_generation (
 kind varchar(16) CHARACTER SET ascii NOT NULL, generation varchar(64) CHARACTER SET ascii NOT NULL,
 phase enum('FILLING','READY','LIVE','STANDBY') NOT NULL DEFAULT 'FILLING',
 cursor_id bigint NOT NULL DEFAULT 0,
 started_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 synced_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 PRIMARY KEY(kind,generation)
);
CREATE TABLE IF NOT EXISTS index_checkpoint (
 generation varchar(64) CHARACTER SET ascii NOT NULL, object_id bigint NOT NULL,
 version bigint NOT NULL, visible boolean NOT NULL, digest char(64) CHARACTER SET ascii NOT NULL,
 recorded_at timestamp(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 PRIMARY KEY(generation,object_id)
);
