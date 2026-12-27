CREATE TABLE IF NOT EXISTS author_card (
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
SELECT 'user_post_view',i,i%4,1 FROM buckets
ON DUPLICATE KEY UPDATE epoch=epoch;

INSERT INTO shard_map (relation_name,bucket,partition_id,epoch)
WITH RECURSIVE buckets(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM buckets WHERE i<255)
SELECT 'user_property_view',i,i%4,1 FROM buckets
ON DUPLICATE KEY UPDATE epoch=epoch;
