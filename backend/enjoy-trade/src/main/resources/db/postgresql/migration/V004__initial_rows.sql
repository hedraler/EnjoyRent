INSERT INTO wallet_backfill(singleton) VALUES(1) ON CONFLICT DO NOTHING;
