INSERT INTO maintenance_gate(resource_name) VALUES('rental_property') ON CONFLICT DO NOTHING;
