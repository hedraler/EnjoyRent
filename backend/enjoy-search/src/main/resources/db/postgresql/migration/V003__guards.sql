CREATE FUNCTION reject_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME USING ERRCODE='23514';
END $$;

CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE FUNCTION touch_index_generation_synced_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.synced_at IS NOT DISTINCT FROM OLD.synced_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.synced_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_synced_at BEFORE UPDATE ON index_generation
    FOR EACH ROW EXECUTE FUNCTION touch_index_generation_synced_at();

CREATE FUNCTION touch_index_checkpoint_recorded_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.recorded_at IS NOT DISTINCT FROM OLD.recorded_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.recorded_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_recorded_at BEFORE UPDATE ON index_checkpoint
    FOR EACH ROW EXECUTE FUNCTION touch_index_checkpoint_recorded_at();
