CREATE TABLE IF NOT EXISTS personal_entry (
    id bigint PRIMARY KEY AUTO_INCREMENT,
    user_id bigint NOT NULL,
    origin enum('DEPOSIT','RENT','WALLET') NOT NULL,
    ref_id bigint NOT NULL,
    kind varchar(32) CHARACTER SET ascii NOT NULL,
    ref_key varchar(120) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    original_key varchar(120) CHARACTER SET ascii COLLATE ascii_bin,
    happened_at timestamp(3) NOT NULL,
    amount_fen bigint NOT NULL,
    available_delta bigint NOT NULL DEFAULT 0,
    frozen_delta bigint NOT NULL DEFAULT 0,
    booking_id bigint,
    contract_id bigint,
    bill_id bigint,
    gross_fen bigint,
    credit_fen bigint NOT NULL DEFAULT 0,
    discount_fen bigint NOT NULL DEFAULT 0,
    coupon_id bigint,
    UNIQUE KEY ix_entry(origin,ref_id,user_id,kind),
    INDEX ix_user_time (user_id,happened_at DESC,id DESC),
    INDEX ix_type_time (user_id,origin,happened_at DESC,id DESC),
    INDEX ix_reversal (user_id,ref_key),
    CONSTRAINT ck_personal_wallet CHECK(origin<>'WALLET' OR amount_fen=available_delta+frozen_delta)
);
CREATE TABLE IF NOT EXISTS wallet_backfill (
    singleton int PRIMARY KEY,
    through_id bigint NOT NULL DEFAULT 0,
    complete boolean NOT NULL DEFAULT FALSE,
    changed_at timestamp(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
);
INSERT INTO wallet_backfill(singleton) VALUES(1) ON DUPLICATE KEY UPDATE singleton=singleton;
CREATE TABLE IF NOT EXISTS coupon_control (
    campaign_id bigint PRIMARY KEY,
    operation enum('REPAIR','STOP','PUBLISH') NOT NULL,
    token varchar(40) CHARACTER SET ascii NOT NULL,
    expires_at timestamp(3) NOT NULL,
    FOREIGN KEY(campaign_id) REFERENCES coupon_campaign(id)
);
