-- 可选。存放人工核实覆盖整条旧会话的历史证据，保留核对凭据编号。
CREATE TABLE IF NOT EXISTS conversation_scope_evidence (
 legacy_id BIGINT PRIMARY KEY, low_scope ENUM('PERSONAL','OWNER') NOT NULL,
 high_scope ENUM('PERSONAL','OWNER') NOT NULL, evidence_ref VARCHAR(230) NOT NULL,
 FOREIGN KEY(legacy_id) REFERENCES conversation(id), CHECK(CHAR_LENGTH(TRIM(evidence_ref))>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
