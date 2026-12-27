CREATE TABLE IF NOT EXISTS verified_email (
    user_id bigint PRIMARY KEY,
    email varchar(254) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    verified_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_verified_account FOREIGN KEY(user_id) REFERENCES app_user(id)
);
CREATE TABLE IF NOT EXISTS registration_challenge (
    address_key binary(32) PRIMARY KEY,
    purpose varchar(16) CHARACTER SET ascii NOT NULL,
    batch_id char(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    code_digest binary(32) NOT NULL,
    created_at timestamp(3) NOT NULL,
    expires_at timestamp(3) NOT NULL,
    attempts tinyint unsigned NOT NULL DEFAULT 0,
    state enum('SENDING','READY','FAILED','LOCKED','USED') NOT NULL,
    KEY idx_expires(expires_at),
    CHECK(attempts<=5)
);
CREATE TABLE IF NOT EXISTS mail_rate (
    bucket binary(32) NOT NULL,
    window_start bigint NOT NULL,
    hits int unsigned NOT NULL,
    PRIMARY KEY (bucket,window_start),
    KEY idx_window(window_start)
);
