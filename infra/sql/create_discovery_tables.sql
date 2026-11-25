-- MySQL 8.4；显式安装，只新增地区与浏览关系，不修改历史帖子及推广来源。
SET SESSION time_zone = '+00:00';
CREATE TABLE post_region (
 post_id BIGINT PRIMARY KEY, province VARCHAR(50) NOT NULL, city VARCHAR(50) NOT NULL, district VARCHAR(50) NOT NULL,
 FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE user_post_view (
 user_id BIGINT NOT NULL, post_id BIGINT NOT NULL,
 viewed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,post_id), FOREIGN KEY(user_id) REFERENCES app_user(id),
 FOREIGN KEY(post_id) REFERENCES community_post(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE user_property_view (
 user_id BIGINT NOT NULL, property_id BIGINT NOT NULL,
 viewed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
 PRIMARY KEY(user_id,property_id), FOREIGN KEY(user_id) REFERENCES app_user(id),
 FOREIGN KEY(property_id) REFERENCES rental_property(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
