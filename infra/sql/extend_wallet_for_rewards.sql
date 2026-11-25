-- 按create_wallet_tables.sql之后显式执行；扩展结算，不修改任何历史分录。
ALTER TABLE wallet_account DROP CHECK ck_wallet_type, DROP CHECK ck_wallet_balances,
 ADD CONSTRAINT ck_wallet_type CHECK((account_type='USER' AND owner_user_id IS NOT NULL AND account_code=CONCAT('USER:',owner_user_id)) OR (account_type='SIMULATION_CLEARING' AND owner_user_id IS NULL AND account_code='SYSTEM:SIMULATION_CLEARING') OR (account_type='PLATFORM_FEE' AND owner_user_id IS NULL AND account_code='SYSTEM:PLATFORM_FEE')),
 ADD CONSTRAINT ck_wallet_balances CHECK((account_type='USER' AND available_fen>=0 AND frozen_fen>=0 AND available_fen+frozen_fen<=1000000000000) OR (account_type='SIMULATION_CLEARING' AND frozen_fen=0) OR (account_type='PLATFORM_FEE' AND available_fen>=0 AND frozen_fen=0));
ALTER TABLE wallet_transaction DROP CHECK ck_wallet_transaction_kind,
 ADD CONSTRAINT ck_wallet_transaction_kind CHECK(kind IN ('SIMULATED_TOP_UP','RESERVE','RELEASE','REWARD_NET','REWARD_FEE','REVERSAL'));
ALTER TABLE wallet_reservation ADD settlement_key VARCHAR(96) NULL,
 DROP CHECK ck_wallet_reservation_state,
 ADD CONSTRAINT ck_wallet_reservation_state CHECK((status='RESERVED' AND release_transaction_id IS NULL AND released_at IS NULL AND settlement_key IS NULL) OR (status='RELEASED' AND release_transaction_id IS NOT NULL AND released_at IS NOT NULL AND settlement_key IS NULL) OR (status='SETTLED' AND release_transaction_id IS NULL AND released_at IS NOT NULL AND settlement_key IS NOT NULL));
INSERT INTO wallet_account(account_code,account_type) VALUES('SYSTEM:PLATFORM_FEE','PLATFORM_FEE');
