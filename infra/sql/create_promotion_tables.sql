-- MySQL 8.4；显式安装，禁止应用启动时自动迁移。
SET SESSION time_zone = '+00:00';
CREATE TABLE creator_profile (
 user_id BIGINT PRIMARY KEY, display_name VARCHAR(40) NOT NULL, bio VARCHAR(500) NOT NULL,
 rules_version VARCHAR(24) NOT NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE cooperation (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, unit_id BIGINT NOT NULL, owner_user_id BIGINT NOT NULL,
 creator_user_id BIGINT NOT NULL, arrival_fen BIGINT NOT NULL, deal_fen BIGINT NOT NULL,
 fee_per_mille INT NOT NULL DEFAULT 6, rules_version VARCHAR(24) NOT NULL,
 expires_at TIMESTAMP(3) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'PENDING', version BIGINT NOT NULL DEFAULT 0,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reason VARCHAR(500) NOT NULL DEFAULT '', accepted_at TIMESTAMP(3) NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 active_creator BIGINT GENERATED ALWAYS AS(CASE WHEN status IN ('PENDING','ACTIVE') THEN creator_user_id ELSE NULL END) STORED,
 UNIQUE KEY uk_cooperation_request(creator_user_id,request_id), UNIQUE KEY uk_cooperation_open(unit_id,active_creator),
 KEY idx_cooperation_owner(owner_user_id,id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 FOREIGN KEY(owner_user_id) REFERENCES app_user(id), FOREIGN KEY(creator_user_id) REFERENCES app_user(id),
 CHECK(owner_user_id<>creator_user_id), CHECK(arrival_fen BETWEEN 0 AND 100000000 AND deal_fen BETWEEN 0 AND 100000000),
 CHECK(arrival_fen+deal_fen>0), CHECK(fee_per_mille=6), CHECK(status IN ('PENDING','ACTIVE','REJECTED','REVOKED','EXPIRED')),
 CHECK(version>=0), CHECK(status<>'ACTIVE' OR accepted_at IS NOT NULL)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SET @home_search_saved_stopword = @@SESSION.innodb_ft_enable_stopword;
SET SESSION innodb_ft_enable_stopword = OFF;
CREATE TABLE community_post (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, author_user_id BIGINT NOT NULL, title VARCHAR(100) NOT NULL,
 body TEXT NOT NULL, photo_ids_json JSON NOT NULL, cooperation_id BIGINT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'PUBLIC', version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(author_user_id) REFERENCES app_user(id), FOREIGN KEY(cooperation_id) REFERENCES cooperation(id),
 KEY idx_post_public(status,id), KEY idx_post_author(author_user_id,id),
 FULLTEXT KEY ft_home_post_text (title,body) WITH PARSER ngram,
 CHECK(status IN ('PUBLIC','HIDDEN')), CHECK(JSON_LENGTH(photo_ids_json)<=9)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
SET SESSION innodb_ft_enable_stopword = @home_search_saved_stopword;
CREATE TABLE IF NOT EXISTS creator_application (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    applicant_user_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    display_name VARCHAR(40) NOT NULL,
    bio VARCHAR(500) NOT NULL DEFAULT '',
    sample_type VARCHAR(8) NOT NULL,
    post_id BIGINT NULL,
    sample_title VARCHAR(100) NOT NULL,
    sample_body TEXT NOT NULL,
    photo_ids_json JSON NOT NULL,
    draft_title VARCHAR(100) NOT NULL DEFAULT '',
    draft_body TEXT NOT NULL,
    agree_rules BOOLEAN NOT NULL,
    rules_version VARCHAR(24) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    reviewer_user_id BIGINT NULL,
    review_reason VARCHAR(500) NULL,
    reviewed_at TIMESTAMP(3) NULL,
    pending_applicant BIGINT GENERATED ALWAYS AS (CASE WHEN status='PENDING' THEN applicant_user_id END) STORED,
    UNIQUE KEY uk_creator_application_pending (pending_applicant),
    UNIQUE KEY uk_creator_application_request (applicant_user_id, request_id),
    KEY idx_creator_application_applicant (applicant_user_id, id),
    KEY idx_creator_application_status (status, id),
    FOREIGN KEY (applicant_user_id) REFERENCES app_user(id),
    FOREIGN KEY (reviewer_user_id) REFERENCES app_user(id),
    FOREIGN KEY (post_id) REFERENCES community_post(id),
    CHECK (agree_rules = TRUE),
    CHECK ((sample_type='DRAFT' AND post_id IS NULL) OR (sample_type='POST' AND post_id IS NOT NULL)),
    CHECK (JSON_TYPE(photo_ids_json)='ARRAY' AND JSON_LENGTH(photo_ids_json)<=9),
    CHECK ((status='PENDING' AND reviewer_user_id IS NULL AND reviewed_at IS NULL)
        OR (status IN ('APPROVED','REJECTED') AND reviewer_user_id IS NOT NULL AND reviewed_at IS NOT NULL)),
    CHECK (status<>'REJECTED' OR (review_reason IS NOT NULL AND CHAR_LENGTH(TRIM(review_reason))>0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE promotion_touch (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, tenant_user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 cooperation_id BIGINT NOT NULL, unit_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(tenant_user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id),
 FOREIGN KEY(cooperation_id) REFERENCES cooperation(id), FOREIGN KEY(unit_id) REFERENCES rental_unit(id),
 KEY idx_touch_source(tenant_user_id,unit_id,created_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE operation_event (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, actor_user_id BIGINT NULL, actor_kind VARCHAR(16) NOT NULL, subject_type VARCHAR(32) NOT NULL,
 subject_id BIGINT NOT NULL, action VARCHAR(40) NOT NULL, detail VARCHAR(1000) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(actor_user_id) REFERENCES app_user(id), KEY idx_event_subject(subject_type,subject_id,id),
 CHECK((actor_kind='USER' AND actor_user_id IS NOT NULL) OR (actor_kind='SYSTEM' AND actor_user_id IS NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
