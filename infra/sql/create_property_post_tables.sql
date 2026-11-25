-- 首页房源帖子互动增量，依赖 rental_property、app_user 与 user_profile。
-- 仅创建新表，不改写既有房源、用户资料及社区帖子收藏。
SET SESSION time_zone = '+00:00';
CREATE TABLE property_post_like (
 property_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(property_id,user_id), KEY idx_property_like_user(user_id,property_id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE property_post_favorite (
 property_id BIGINT NOT NULL, user_id BIGINT NOT NULL,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(property_id,user_id), KEY idx_property_favorite_user(user_id,property_id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE property_post_comment (
 id BIGINT AUTO_INCREMENT PRIMARY KEY, property_id BIGINT NOT NULL, author_user_id BIGINT NOT NULL,
 body VARCHAR(1000) NOT NULL, request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
 deleted BOOLEAN NOT NULL DEFAULT FALSE,
 created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 UNIQUE KEY uk_property_comment_request(property_id,author_user_id,request_id),
 KEY idx_property_comment_list(property_id,deleted,id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id), FOREIGN KEY(author_user_id) REFERENCES app_user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
