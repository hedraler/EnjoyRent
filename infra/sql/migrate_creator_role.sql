-- MySQL 8.4。先停止旧后端，再由MigrateCreatorRole工具显式迁移；工具支持重复检查和中断后续跑。
-- 表和字段原位改名，主键、关系、金额及历史JSON快照均不重写。
SET SESSION time_zone = '+00:00';
RENAME TABLE promoter_profile TO creator_profile;
ALTER TABLE cooperation
 DROP FOREIGN KEY cooperation_ibfk_3,
 DROP CHECK cooperation_chk_1,
 CHANGE COLUMN promoter_user_id creator_user_id BIGINT NOT NULL,
 CHANGE COLUMN active_promoter active_creator BIGINT GENERATED ALWAYS AS(CASE WHEN status IN ('PENDING','ACTIVE') THEN creator_user_id ELSE NULL END) STORED,
 ADD CONSTRAINT cooperation_chk_1 CHECK(owner_user_id<>creator_user_id),
 ADD CONSTRAINT fk_cooperation_creator FOREIGN KEY(creator_user_id) REFERENCES app_user(id);
ALTER TABLE reward_claim RENAME COLUMN promoter_user_id TO creator_user_id;
ALTER TABLE user_role DROP CHECK ck_user_role_role,
 ADD CONSTRAINT ck_user_role_role CHECK(role IN ('TENANT','OWNER','PROMOTER','CREATOR','ADMIN'));
INSERT INTO user_role(user_id,role,created_at)
 SELECT legacy.user_id,'CREATOR',legacy.created_at FROM user_role AS legacy WHERE legacy.role='PROMOTER'
 ON DUPLICATE KEY UPDATE created_at=LEAST(user_role.created_at,VALUES(created_at));
DELETE FROM user_role WHERE role='PROMOTER';
ALTER TABLE user_role DROP CHECK ck_user_role_role,
 ADD CONSTRAINT ck_user_role_role CHECK(role IN ('TENANT','OWNER','CREATOR','ADMIN'));
