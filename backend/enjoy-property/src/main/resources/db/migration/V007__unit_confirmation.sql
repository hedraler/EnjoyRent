-- 确认序列与房源数据版本分别维护，释放后不会再接收激活。
CREATE TABLE IF NOT EXISTS unit_confirmation (
    operation_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    sequence_no bigint NOT NULL,
    FOREIGN KEY (operation_id) REFERENCES unit_decision(operation_id)
);
