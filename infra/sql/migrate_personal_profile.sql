-- MySQL 8. Existing installations: run once before deploying the expanded profile API.
-- All three columns default to NULL. Account IDs, registration times and existing profiles are unchanged.
ALTER TABLE user_profile
    ADD COLUMN avatar_file_id BIGINT NULL,
    ADD COLUMN email VARCHAR(254) NULL,
    ADD COLUMN contact VARCHAR(100) NULL,
    ADD CONSTRAINT fk_user_profile_avatar FOREIGN KEY (avatar_file_id) REFERENCES file_object(id);
