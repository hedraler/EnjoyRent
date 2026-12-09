-- 先执行 migrate_conversation_merge_targets.sql，再切换到读取 conversation.merged_into_id 的后端。
DROP TABLE IF EXISTS conversation_legacy_map, conversation_scope_evidence;
