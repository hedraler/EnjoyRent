-- 聊天升级前的真实表结构。其余业务表只保留本测试使用的键。
CREATE TABLE operation_event(id BIGINT PRIMARY KEY);
CREATE TABLE rental_property(id BIGINT PRIMARY KEY, owner_user_id BIGINT NOT NULL);
CREATE TABLE community_post(id BIGINT PRIMARY KEY);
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
CREATE TABLE message_post_share (
 message_id BIGINT PRIMARY KEY, post_id BIGINT NOT NULL,
 FOREIGN KEY(message_id) REFERENCES consultation_message(id),
 FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE post_share_request (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, sender_user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 note VARCHAR(1000) NOT NULL, recipients_json JSON NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_post_share_request(sender_user_id,request_id),
 FOREIGN KEY(sender_user_id) REFERENCES app_user(id), FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE post_share_recipient (
 request_id BIGINT NOT NULL, recipient_user_id BIGINT NOT NULL, conversation_id BIGINT NOT NULL,
 post_message_id BIGINT NOT NULL, note_message_id BIGINT NULL,
 PRIMARY KEY(request_id,recipient_user_id), UNIQUE KEY uk_share_post_message(post_message_id),
 FOREIGN KEY(request_id) REFERENCES post_share_request(id), FOREIGN KEY(recipient_user_id) REFERENCES app_user(id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id), FOREIGN KEY(post_message_id) REFERENCES consultation_message(id),
 FOREIGN KEY(note_message_id) REFERENCES consultation_message(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
