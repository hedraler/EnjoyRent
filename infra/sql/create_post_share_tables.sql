-- 帖子分享、批次去重及社区帖子点赞；不改写既有文字消息。
SET SESSION time_zone = '+00:00';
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
 PRIMARY KEY(request_id,conversation_id), UNIQUE KEY uk_share_post_message(post_message_id),
 FOREIGN KEY(request_id) REFERENCES post_share_request(id), FOREIGN KEY(recipient_user_id) REFERENCES app_user(id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id), FOREIGN KEY(post_message_id) REFERENCES consultation_message(id),
 FOREIGN KEY(note_message_id) REFERENCES consultation_message(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE community_post_like (
 post_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(post_id,user_id), FOREIGN KEY(post_id) REFERENCES community_post(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
