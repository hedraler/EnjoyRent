INSERT INTO shard_map (relation_name,bucket,partition_id,epoch) SELECT 'user_post_view',i,i%4,1 FROM generate_series(0,255) AS i ON CONFLICT DO NOTHING;
INSERT INTO shard_map (relation_name,bucket,partition_id,epoch) SELECT 'user_property_view',i,i%4,1 FROM generate_series(0,255) AS i ON CONFLICT DO NOTHING;
INSERT INTO maintenance_gate VALUES('community_post') ON CONFLICT DO NOTHING;
INSERT INTO home_rank_build(singleton) VALUES(1) ON CONFLICT DO NOTHING;
