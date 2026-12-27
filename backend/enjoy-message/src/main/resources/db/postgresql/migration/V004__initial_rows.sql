INSERT INTO shard_map (relation_name,bucket,partition_id,epoch) SELECT 'social_notification',i,i%4,1 FROM generate_series(0,255) AS i ON CONFLICT DO NOTHING;
