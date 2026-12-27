-- 本地只保存审核所需的账号开关和版本。写资金前仍须由用户服务复核。
CREATE TABLE IF NOT EXISTS wallet_member (
  user_id bigint PRIMARY KEY,
  enabled boolean NOT NULL,
  revision bigint NOT NULL
);
CREATE TABLE IF NOT EXISTS wallet_command (
  operation_id varchar(96) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
  action varchar(20) NOT NULL,
  fingerprint binary(32) NOT NULL,
  state varchar(16) NOT NULL,
  reservation_id bigint NULL,
  changed_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  FOREIGN KEY(reservation_id) REFERENCES wallet_reservation(id),
  CHECK (state IN ('PENDING','DONE','CANCELLED'))
);
INSERT INTO wallet_account(account_code,account_type)
  SELECT 'SYSTEM:SIMULATION_CLEARING','SIMULATION_CLEARING' FROM DUAL
  WHERE NOT EXISTS(SELECT 1 FROM wallet_account WHERE account_code='SYSTEM:SIMULATION_CLEARING');
INSERT INTO wallet_account(account_code,account_type)
  SELECT 'SYSTEM:PLATFORM_FEE','PLATFORM_FEE' FROM DUAL
  WHERE NOT EXISTS(SELECT 1 FROM wallet_account WHERE account_code='SYSTEM:PLATFORM_FEE');
