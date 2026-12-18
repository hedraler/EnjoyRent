-- 先在目标库安装统计版本表，再切换所有房源互动写入口。已有互动沿用版本 0。
CREATE TABLE IF NOT EXISTS property_stats_version (
    property_id BIGINT NOT NULL PRIMARY KEY,
    version BIGINT NOT NULL,
    FOREIGN KEY (property_id) REFERENCES rental_property(id),
    CHECK (version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
