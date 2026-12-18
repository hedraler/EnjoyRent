-- 先迁移标记行，再部署所有房源写入端。旧版在途事务结束后可启用房源 ID 判否。
CREATE TABLE IF NOT EXISTS maintenance_gate (
    resource_name VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY
) ENGINE=InnoDB;
INSERT IGNORE INTO maintenance_gate(resource_name) VALUES ('rental_property');
