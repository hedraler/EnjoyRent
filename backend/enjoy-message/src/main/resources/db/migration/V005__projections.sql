CREATE TABLE IF NOT EXISTS member_card (
    id bigint PRIMARY KEY,
    username varchar(32) NOT NULL,
    display_name varchar(80) NOT NULL,
    bio varchar(2000) NOT NULL,
    avatar_file_id bigint NULL,
    enabled boolean NOT NULL,
    owner_role boolean NOT NULL,
    creator_role boolean NOT NULL,
    created_at timestamp(3) NOT NULL,
    revision bigint NOT NULL
);

CREATE TABLE IF NOT EXISTS shard_map (
    relation_name varchar(32) CHARACTER SET ascii NOT NULL,
    bucket tinyint unsigned NOT NULL,
    partition_id tinyint unsigned NOT NULL,
    epoch bigint unsigned NOT NULL,
    PRIMARY KEY(relation_name,bucket),
    CHECK(partition_id<4)
);

INSERT INTO shard_map (relation_name,bucket,partition_id,epoch)
WITH RECURSIVE buckets(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM buckets WHERE i<255)
SELECT 'social_notification',i,i%4,1 FROM buckets
ON DUPLICATE KEY UPDATE epoch=epoch;

CREATE TABLE IF NOT EXISTS home_card (
    property_id bigint PRIMARY KEY,
    revision bigint NOT NULL,
    visible boolean NOT NULL,
    title varchar(512) NULL,
    photo_id bigint NULL
);
CREATE TABLE IF NOT EXISTS comment_card (
    comment_id bigint PRIMARY KEY,
    property_id bigint NOT NULL,
    revision bigint NOT NULL,
    reply_author_id bigint NULL,
    deleted boolean NOT NULL,
    body varchar(2000) NULL
);
CREATE TABLE IF NOT EXISTS follow_state (
    follower_user_id bigint NOT NULL,
    followed_user_id bigint NOT NULL,
    revision bigint NOT NULL,
    active boolean NOT NULL,
    PRIMARY KEY(follower_user_id,followed_user_id)
);
