-- 仅扩展旧会话类型约束，不改写既有消息或会话。由显式安装工具先识别旧结构再执行。
ALTER TABLE conversation DROP CHECK conversation_chk_2,
 ADD CONSTRAINT chk_conversation_context CHECK(context_type IN ('PROPERTY','POST','USER'));
