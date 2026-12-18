-- MySQL 8。停止旧聊天和分享写入后，在同一连接中执行一次。新库直接安装最新初始化脚本。
-- 可在升级前运行 prepare_chat_scope_evidence.sql 并录入已有的整条会话身份凭据。
CREATE TABLE IF NOT EXISTS conversation_scope_evidence (
 legacy_id BIGINT PRIMARY KEY, low_scope ENUM('PERSONAL','OWNER') NOT NULL,
 high_scope ENUM('PERSONAL','OWNER') NOT NULL, evidence_ref VARCHAR(230) NOT NULL,
 FOREIGN KEY(legacy_id) REFERENCES conversation(id), CHECK(CHAR_LENGTH(TRIM(evidence_ref))>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
ALTER TABLE conversation
 ADD low_scope ENUM('PERSONAL','OWNER') NULL, ADD high_scope ENUM('PERSONAL','OWNER') NULL,
 ADD legacy_only BOOLEAN NOT NULL DEFAULT TRUE,
 ADD UNIQUE KEY uk_conversation_scopes(user_low,low_scope,user_high,high_scope),
 ADD KEY idx_conversation_high_scope(user_high,high_scope,id);
CREATE TABLE conversation_context (
 conversation_id BIGINT NOT NULL, context_type VARCHAR(16) NOT NULL, context_id BIGINT NOT NULL,
 PRIMARY KEY(conversation_id,context_type,context_id),
 FOREIGN KEY(conversation_id) REFERENCES conversation(id),
 CHECK(context_type IN ('PROPERTY','POST','COOPERATION') AND context_id>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE conversation_legacy_map (
 legacy_id BIGINT PRIMARY KEY, conversation_id BIGINT NOT NULL,
 original_type VARCHAR(16) NOT NULL, original_id BIGINT NOT NULL, evidence VARCHAR(255) NOT NULL,
 resolution ENUM('VERIFIED','PENDING') NOT NULL,
 FOREIGN KEY(legacy_id) REFERENCES conversation(id), FOREIGN KEY(conversation_id) REFERENCES conversation(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
ALTER TABLE consultation_message ADD context_type VARCHAR(16) NULL, ADD context_id BIGINT NULL;
ALTER TABLE post_share_recipient DROP PRIMARY KEY, ADD PRIMARY KEY(request_id,conversation_id);
START TRANSACTION;
-- 旧房源入口固定联系出租方。按账号自动投递过分享的会话或缺乏身份证据的主页、帖子会话进入复核。
INSERT INTO conversation_legacy_map(legacy_id,conversation_id,original_type,original_id,evidence,resolution)
WITH evidence AS (
 SELECT c.id,c.user_low,c.user_high,c.context_type,c.context_id,
    CASE WHEN e.legacy_id IS NOT NULL THEN e.low_scope WHEN p.id IS NOT NULL AND sh.conversation_id IS NULL
      THEN IF(c.user_low=p.owner_user_id,'OWNER','PERSONAL') END ls,
    CASE WHEN e.legacy_id IS NOT NULL THEN e.high_scope WHEN p.id IS NOT NULL AND sh.conversation_id IS NULL
      THEN IF(c.user_high=p.owner_user_id,'OWNER','PERSONAL') END hs,
    CASE WHEN e.legacy_id IS NOT NULL THEN CONCAT('REVIEWED: ',e.evidence_ref)
         WHEN sh.conversation_id IS NOT NULL THEN 'ACCOUNT_ROUTED_SHARE'
         WHEN p.id IS NOT NULL THEN 'PROPERTY_LANDLORD' ELSE 'UNPROVEN_PARTICIPANT_SCOPES' END reason
 FROM conversation c LEFT JOIN conversation_scope_evidence e ON e.legacy_id=c.id
 LEFT JOIN rental_property p ON c.context_type='PROPERTY' AND p.id=c.context_id AND p.owner_user_id IN (c.user_low,c.user_high)
 LEFT JOIN (SELECT DISTINCT conversation_id FROM post_share_recipient UNION
            SELECT m.conversation_id FROM consultation_message m JOIN message_post_share s ON s.message_id=m.id) sh ON sh.conversation_id=c.id
)
SELECT id, IF(ls IS NULL,id,MIN(id) OVER(PARTITION BY user_low,ls,user_high,hs)),context_type,context_id,reason,
       IF(ls IS NULL,'PENDING','VERIFIED') FROM evidence;
UPDATE conversation c JOIN conversation_legacy_map a ON a.legacy_id=c.id AND a.conversation_id=c.id
 LEFT JOIN conversation_scope_evidence e ON e.legacy_id=c.id
 LEFT JOIN rental_property p ON a.original_type='PROPERTY' AND p.id=a.original_id
 SET c.low_scope=COALESCE(e.low_scope,IF(c.user_low=p.owner_user_id,'OWNER','PERSONAL')),
     c.high_scope=COALESCE(e.high_scope,IF(c.user_high=p.owner_user_id,'OWNER','PERSONAL')),c.legacy_only=FALSE
 WHERE a.resolution='VERIFIED';
INSERT INTO conversation_context(conversation_id,context_type,context_id)
 SELECT DISTINCT conversation_id,original_type,original_id FROM conversation_legacy_map
 WHERE original_type IN ('PROPERTY','POST','COOPERATION') AND original_id>0;
UPDATE consultation_message m JOIN conversation_legacy_map a ON a.legacy_id=m.conversation_id
 SET m.conversation_id=a.conversation_id,
     m.context_type=IF(a.original_type IN ('PROPERTY','POST','COOPERATION') AND a.original_id>0,a.original_type,NULL),
     m.context_id=IF(a.original_type IN ('PROPERTY','POST','COOPERATION') AND a.original_id>0,a.original_id,NULL);
UPDATE post_share_recipient r JOIN conversation_legacy_map a ON a.legacy_id=r.conversation_id SET r.conversation_id=a.conversation_id;
-- 卡片及同批附言有精确的分享帖子来源。原入口仍保存在映射和会话来源中。
INSERT INTO conversation_context(conversation_id,context_type,context_id)
 SELECT DISTINCT m.conversation_id,'POST',s.post_id FROM consultation_message m JOIN message_post_share s ON s.message_id=m.id
 ON DUPLICATE KEY UPDATE context_id=conversation_context.context_id;
UPDATE consultation_message m JOIN message_post_share s ON s.message_id=m.id
 SET m.context_type='POST',m.context_id=s.post_id;
UPDATE consultation_message m JOIN post_share_recipient r ON r.note_message_id=m.id
 JOIN post_share_request q ON q.id=r.request_id
 SET m.context_type='POST',m.context_id=q.post_id;
UPDATE notification n JOIN conversation_legacy_map a ON a.legacy_id=n.subject_id SET n.subject_id=a.conversation_id
 WHERE n.subject_type='CONVERSATION';
-- 以已落库的实际会话重建批次目标。附言、卡片、消息主键和 read_at 不作修改。
UPDATE post_share_request q JOIN (
 SELECT request_id,JSON_ARRAYAGG(conversation_id) targets FROM post_share_recipient GROUP BY request_id
) t ON t.request_id=q.id SET q.recipients_json=t.targets;
COMMIT;
ALTER TABLE conversation DROP CHECK chk_conversation_context, DROP INDEX uk_conversation_context,
 DROP COLUMN context_type,DROP COLUMN context_id,ALTER legacy_only SET DEFAULT FALSE,
 ADD CONSTRAINT chk_chat_scopes CHECK((legacy_only=FALSE AND low_scope IS NOT NULL AND high_scope IS NOT NULL
     AND low_scope IN ('PERSONAL','OWNER') AND high_scope IN ('PERSONAL','OWNER'))
   OR (legacy_only=TRUE AND low_scope IS NULL AND high_scope IS NULL));
ALTER TABLE consultation_message ADD CONSTRAINT chk_message_source CHECK(
 (context_type IS NULL AND context_id IS NULL) OR (context_type IS NOT NULL AND context_id IS NOT NULL)),
 ADD FOREIGN KEY(conversation_id,context_type,context_id) REFERENCES conversation_context(conversation_id,context_type,context_id);
