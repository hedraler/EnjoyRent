-- 用户关注与房源互动通知增量；历史通知不会因取消关注、点赞或收藏被删除。
SET SESSION time_zone = '+00:00';
CREATE TABLE user_follow (
 follower_user_id BIGINT NOT NULL, followed_user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(follower_user_id,followed_user_id), KEY idx_followed(followed_user_id,follower_user_id),
 FOREIGN KEY(follower_user_id) REFERENCES app_user(id), FOREIGN KEY(followed_user_id) REFERENCES app_user(id),
 CHECK(follower_user_id<>followed_user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE property_comment_reply (
 comment_id BIGINT PRIMARY KEY, reply_to_comment_id BIGINT NOT NULL,
 FOREIGN KEY(comment_id) REFERENCES property_post_comment(id),
 FOREIGN KEY(reply_to_comment_id) REFERENCES property_post_comment(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE social_notification (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, recipient_user_id BIGINT NOT NULL, actor_user_id BIGINT NOT NULL,
 kind VARCHAR(16) NOT NULL, property_id BIGINT NULL, comment_id BIGINT NULL,
 read_at TIMESTAMP(3) NULL, created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 source_event_id VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NULL,
 UNIQUE KEY uk_social_notification_source(recipient_user_id,source_event_id),
 KEY idx_social_notification_inbox(recipient_user_id,kind,id),
 FOREIGN KEY(recipient_user_id) REFERENCES app_user(id), FOREIGN KEY(actor_user_id) REFERENCES app_user(id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(comment_id) REFERENCES property_post_comment(id),
 CHECK(kind IN ('COMMENT','LIKE','FAVORITE','FOLLOW')), CHECK(recipient_user_id<>actor_user_id),
 CHECK((kind='FOLLOW' AND property_id IS NULL AND comment_id IS NULL)
    OR (kind IN ('LIKE','FAVORITE') AND property_id IS NOT NULL AND comment_id IS NULL)
    OR (kind='COMMENT' AND property_id IS NOT NULL AND comment_id IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
