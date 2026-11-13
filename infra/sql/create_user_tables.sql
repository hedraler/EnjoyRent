-- 执行环境：本地 Docker MySQL 8.4，数据库 enjoy_rent
-- 编写日期：2026-11-09
-- 只设置当前连接的时区，使用明确的 UTC 偏移量。
SET SESSION time_zone = '+00:00';

-- 用户账号：密码只保存 BCrypt 哈希，不保存明文。
CREATE TABLE app_user (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '用户ID',
    username VARCHAR(32) NOT NULL COMMENT '用户名，大小写不敏感',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt密码哈希',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '账号是否启用',
    created_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',

    PRIMARY KEY (id),
    UNIQUE KEY uk_app_user_username (username),
    CONSTRAINT ck_app_user_enabled CHECK (enabled IN (0, 1))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '用户账号';

-- 同一用户可以拥有多个角色。
CREATE TABLE user_role (
    user_id BIGINT NOT NULL COMMENT '用户ID',
    role VARCHAR(20) NOT NULL COMMENT '角色编码',
    created_at TIMESTAMP(3) NOT NULL
        DEFAULT CURRENT_TIMESTAMP(3) COMMENT '角色授予时间',

    PRIMARY KEY (user_id, role),
    CONSTRAINT fk_user_role_user
        FOREIGN KEY (user_id) REFERENCES app_user (id),
    CONSTRAINT ck_user_role_role
        CHECK (role IN ('TENANT', 'OWNER', 'PROMOTER', 'ADMIN'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '用户角色';