CREATE FUNCTION reject_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME USING ERRCODE='23514';
END $$;

CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE FUNCTION trg_community_post_allocate() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM maintenance_gate WHERE resource_name='community_post' FOR SHARE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Missing post publication gate'; END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER trg_community_post_allocate BEFORE INSERT ON community_post
    FOR EACH ROW EXECUTE FUNCTION trg_community_post_allocate();
