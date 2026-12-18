-- 社区帖子评论、回复与两类评论点赞；保留既有房源评论和用户资料。
SET SESSION time_zone = '+00:00';
CREATE TABLE community_post_comment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, post_id BIGINT NOT NULL, author_user_id BIGINT NOT NULL,
 body VARCHAR(1000) NOT NULL, request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 reply_to_comment_id BIGINT NULL, deleted BOOLEAN NOT NULL DEFAULT FALSE,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_post_comment_request(post_id,author_user_id,request_id),
 KEY idx_post_comment_list(post_id,deleted,id),
 FOREIGN KEY(post_id) REFERENCES community_post(id), FOREIGN KEY(author_user_id) REFERENCES app_user(id),
 FOREIGN KEY(reply_to_comment_id) REFERENCES community_post_comment(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE community_comment_like (
 comment_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(comment_id,user_id), FOREIGN KEY(comment_id) REFERENCES community_post_comment(id),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE property_comment_like (
 comment_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(comment_id,user_id), FOREIGN KEY(comment_id) REFERENCES property_post_comment(id),
 FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
