SET SESSION time_zone = '+00:00';
CREATE TABLE user_profile (
 user_id BIGINT PRIMARY KEY,display_name VARCHAR(40) NOT NULL,bio VARCHAR(500) NOT NULL,
 updated_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE notification (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, user_id BIGINT NOT NULL, event_id BIGINT NULL,
 title VARCHAR(200) NOT NULL, subject_type VARCHAR(32) NOT NULL, subject_id BIGINT NOT NULL,
 read_at TIMESTAMP(3) NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(user_id) REFERENCES app_user(id), FOREIGN KEY(event_id) REFERENCES operation_event(id),
 UNIQUE KEY uk_notification_event(user_id,event_id), KEY idx_notification_user(user_id,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE conversation (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, user_low BIGINT NOT NULL,user_high BIGINT NOT NULL,
 context_type VARCHAR(16) NOT NULL,context_id BIGINT NOT NULL,
 UNIQUE KEY uk_conversation_context(user_low,user_high,context_type,context_id),
 FOREIGN KEY(user_low) REFERENCES app_user(id), FOREIGN KEY(user_high) REFERENCES app_user(id),
 CHECK(user_low<user_high), CHECK(context_type IN ('PROPERTY','POST'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE consultation_message (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, conversation_id BIGINT NOT NULL,sender_user_id BIGINT NOT NULL,
 body VARCHAR(1000) NOT NULL,request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_message_request(sender_user_id,request_id), KEY idx_message_conversation(conversation_id,id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id), FOREIGN KEY(sender_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE post_favorite (
 user_id BIGINT NOT NULL,post_id BIGINT NOT NULL,created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,post_id), FOREIGN KEY(user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE support_case (
 id BIGINT AUTO_INCREMENT PRIMARY KEY,reporter_user_id BIGINT NOT NULL,subject_type VARCHAR(16) NOT NULL,
 subject_id BIGINT NOT NULL,reason VARCHAR(1000) NOT NULL,evidence_json JSON NOT NULL,
 status VARCHAR(16) NOT NULL DEFAULT 'OPEN',resolution VARCHAR(1000) NOT NULL DEFAULT '',
 reviewer_user_id BIGINT NULL,version BIGINT NOT NULL DEFAULT 0,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),resolved_at TIMESTAMP(3) NULL,
 FOREIGN KEY(reporter_user_id) REFERENCES app_user(id), FOREIGN KEY(reviewer_user_id) REFERENCES app_user(id),
 KEY idx_case_queue(status,id), KEY idx_case_reporter(reporter_user_id,id),
 CHECK(subject_type IN ('POST','BOOKING','INTENT','REWARD')), CHECK(status IN ('OPEN','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE reward_reversal (
 reward_id BIGINT PRIMARY KEY,reviewer_user_id BIGINT NOT NULL,reason VARCHAR(1000) NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 FOREIGN KEY(reward_id) REFERENCES reward_claim(id),FOREIGN KEY(reviewer_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';
CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';
