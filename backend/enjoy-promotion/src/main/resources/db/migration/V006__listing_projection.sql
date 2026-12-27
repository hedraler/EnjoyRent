CREATE TABLE IF NOT EXISTS listing_card (
 id bigint PRIMARY KEY, owner_user_id bigint NOT NULL, verified_owner_id bigint NOT NULL,
 version bigint NOT NULL, revision_number int NOT NULL, status varchar(12) NOT NULL,
 published boolean NOT NULL, rental_mode varchar(12) NOT NULL,
 snapshot_json json NOT NULL, updated_at timestamp(3) NOT NULL,
 INDEX ix_listed(published,status,id)
);
CREATE TABLE IF NOT EXISTS unit_card (
 id bigint PRIMARY KEY,property_id bigint NOT NULL,rented boolean NOT NULL,
 KEY ix_ref(property_id), FOREIGN KEY(property_id) REFERENCES listing_card(id)
);
CREATE TABLE IF NOT EXISTS owner_badge (
 user_id bigint PRIMARY KEY,verified_owner_id bigint NOT NULL,
 KEY ix_owner(verified_owner_id)
);
INSERT INTO maintenance_gate VALUES('community_post') ON DUPLICATE KEY UPDATE resource_name=resource_name;
INSERT INTO home_rank_build(singleton) VALUES(1) ON DUPLICATE KEY UPDATE singleton=singleton;
