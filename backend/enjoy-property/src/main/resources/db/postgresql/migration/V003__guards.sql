CREATE FUNCTION reject_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME USING ERRCODE='23514';
END $$;

CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE FUNCTION touch_rental_property_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.updated_at IS NOT DISTINCT FROM OLD.updated_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.updated_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_updated_at BEFORE UPDATE ON rental_property
    FOR EACH ROW EXECUTE FUNCTION touch_rental_property_updated_at();

CREATE FUNCTION touch_unit_decision_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.updated_at IS NOT DISTINCT FROM OLD.updated_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.updated_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_updated_at BEFORE UPDATE ON unit_decision
    FOR EACH ROW EXECUTE FUNCTION touch_unit_decision_updated_at();
