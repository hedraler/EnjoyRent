-- 环境：本地 MySQL 8.4 / enjoy_rent；编写日期：2026-11-14。
-- 显式执行并核验后在docs/owner-catalog.md记录执行结果；不自动迁移、不覆盖既有表。
SET SESSION time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS maintenance_gate (
    resource_name VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY
) ENGINE=InnoDB;
INSERT IGNORE INTO maintenance_gate(resource_name) VALUES ('rental_property');

CREATE TABLE verified_owner (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    identity_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legal_name VARCHAR(80) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_verified_identity (identity_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE owner_profile (
    user_id BIGINT NOT NULL PRIMARY KEY,
    verified_owner_id BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (user_id) REFERENCES app_user(id),
    FOREIGN KEY (verified_owner_id) REFERENCES verified_owner(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE owner_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    applicant_user_id BIGINT NOT NULL,
    legal_name VARCHAR(80) NOT NULL,
    identity_file_ids_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    review_reason VARCHAR(500) NULL,
    reviewer_user_id BIGINT NULL,
    verified_owner_id BIGINT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reviewed_at TIMESTAMP(3) NULL,
    pending_user_id BIGINT GENERATED ALWAYS AS (CASE WHEN status='PENDING' THEN applicant_user_id ELSE NULL END) STORED,
    UNIQUE KEY uk_owner_pending (pending_user_id),
    KEY idx_owner_applicant (applicant_user_id,id),
    KEY idx_owner_review_queue (status,id),
    FOREIGN KEY (applicant_user_id) REFERENCES app_user(id),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    FOREIGN KEY (verified_owner_id) REFERENCES verified_owner(id),
    CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    CHECK (JSON_LENGTH(identity_file_ids_json) BETWEEN 1 AND 3),
    CHECK ((status='PENDING' AND reviewer_user_id IS NULL AND reviewed_at IS NULL)
        OR (status<>'PENDING' AND reviewer_user_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (status<>'APPROVED' OR verified_owner_id IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE review_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    subject_type VARCHAR(16) NOT NULL,
    subject_id BIGINT NOT NULL,
    revision_number INT NOT NULL,
    reviewer_user_id BIGINT NOT NULL,
    decision VARCHAR(16) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_review_once (subject_type,subject_id,revision_number),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    CHECK (subject_type IN ('OWNER','PROPERTY')),
    CHECK (decision IN ('APPROVED','REJECTED')),
    CHECK (revision_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE rental_property (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    owner_user_id BIGINT NOT NULL,
    verified_owner_id BIGINT NOT NULL,
    rental_mode VARCHAR(16) NOT NULL,
    address_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
    published BOOLEAN NOT NULL DEFAULT FALSE,
    version BIGINT NOT NULL DEFAULT 0,
    revision_number INT NOT NULL DEFAULT 1,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    KEY idx_property_owner (owner_user_id,id),
    KEY idx_property_public (published,status,id),
    UNIQUE KEY uk_owner_property_address (verified_owner_id,address_key),
    FOREIGN KEY (owner_user_id) REFERENCES app_user(id),
    FOREIGN KEY (verified_owner_id) REFERENCES verified_owner(id),
    CHECK (rental_mode IN ('WHOLE','ROOM')),
    CHECK (status IN ('DRAFT','PENDING','APPROVED','REJECTED')),
    CHECK (published IN (0,1)),
    CHECK (published=FALSE OR status='APPROVED'),
    CHECK (version>=0 AND revision_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE rental_unit (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    unit_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    UNIQUE KEY uk_property_unit (property_id,unit_code),
    FOREIGN KEY (property_id) REFERENCES rental_property(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE property_revision (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    property_id BIGINT NOT NULL,
    revision_number INT NOT NULL,
    snapshot_json JSON NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uk_property_revision (property_id,revision_number),
    FOREIGN KEY (property_id) REFERENCES rental_property(id),
    CHECK (revision_number>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS owner_housing_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    applicant_user_id BIGINT NOT NULL,
    identity_application_id BIGINT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legal_name VARCHAR(80) NOT NULL,
    certificate_file_ids_json JSON NOT NULL,
    certificate_number VARCHAR(160) NOT NULL,
    property_location VARCHAR(200) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    reviewer_user_id BIGINT NULL,
    review_reason VARCHAR(500) NULL,
    reviewed_at TIMESTAMP(3) NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    rental_property_id BIGINT NULL,
    UNIQUE KEY uk_housing_identity (identity_application_id),
    UNIQUE KEY uk_housing_request (applicant_user_id,request_id),
    UNIQUE KEY uk_housing_listing (rental_property_id),
    KEY idx_housing_review (status,id),
    KEY idx_housing_certificate (applicant_user_id,certificate_number),
    FOREIGN KEY (applicant_user_id) REFERENCES app_user(id),
    FOREIGN KEY (identity_application_id) REFERENCES owner_application(id),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    FOREIGN KEY (rental_property_id) REFERENCES rental_property(id),
    CHECK (JSON_TYPE(certificate_file_ids_json)='ARRAY' AND JSON_LENGTH(certificate_file_ids_json) BETWEEN 1 AND 10),
    CHECK (status IN ('PENDING','APPROVED','REJECTED')),
    CHECK ((status='PENDING' AND reviewer_user_id IS NULL AND reviewed_at IS NULL)
        OR (status<>'PENDING' AND reviewer_user_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (rental_property_id IS NULL OR status='APPROVED')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
