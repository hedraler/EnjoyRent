INSERT INTO maintenance_gate(resource_name) VALUES('rental_property') ON DUPLICATE KEY UPDATE resource_name=resource_name;

CREATE TABLE IF NOT EXISTS housing_link (
    housing_id bigint PRIMARY KEY,
    property_id bigint NOT NULL UNIQUE,
    fingerprint char(64) CHARACTER SET ascii NOT NULL,
    confirmed boolean NOT NULL DEFAULT 0,
    created_at timestamp(3) DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (property_id) REFERENCES rental_property(id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS unit_decision (
    operation_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    unit_id bigint NOT NULL,
    property_id bigint NOT NULL,
    requester bigint NOT NULL,
    purpose enum('BOOK','INTENT','LEASE','CHANGE') NOT NULL,
    phase enum('HELD','ACTIVE','RELEASED') NOT NULL,
    revision bigint NOT NULL,
    expires_at timestamp(3) NULL DEFAULT NULL,
    updated_at timestamp(3) DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    INDEX ix_visible (unit_id,purpose,phase),
    INDEX ix_guard (property_id,phase,expires_at),
    FOREIGN KEY (property_id) REFERENCES rental_property(id),
    FOREIGN KEY (unit_id) REFERENCES rental_unit(id)
) ENGINE=InnoDB;
