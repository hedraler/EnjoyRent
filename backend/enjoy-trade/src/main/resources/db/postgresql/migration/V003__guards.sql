CREATE FUNCTION reject_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME USING ERRCODE='23514';
END $$;

CREATE TRIGGER deposit_transaction_no_update BEFORE UPDATE ON deposit_transaction
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER deposit_transaction_no_delete BEFORE DELETE ON deposit_transaction
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER deposit_entry_no_update BEFORE UPDATE ON deposit_entry
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER deposit_entry_no_delete BEFORE DELETE ON deposit_entry
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER rent_payment_no_update BEFORE UPDATE ON rent_payment
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER rent_payment_no_delete BEFORE DELETE ON rent_payment
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE FUNCTION touch_booking_reschedule_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.updated_at IS NOT DISTINCT FROM OLD.updated_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.updated_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_updated_at BEFORE UPDATE ON booking_reschedule
    FOR EACH ROW EXECUTE FUNCTION touch_booking_reschedule_updated_at();

CREATE FUNCTION booking_status_time_insert() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.status_changed_at := NEW.created_at;
    RETURN NEW;
END $$;
CREATE TRIGGER booking_status_time_insert BEFORE INSERT ON booking
    FOR EACH ROW EXECUTE FUNCTION booking_status_time_insert();

CREATE FUNCTION booking_status_time_update() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.status_changed_at := CASE WHEN NEW.status <> OLD.status THEN statement_timestamp() ELSE COALESCE(OLD.status_changed_at,NEW.status_changed_at) END;
    RETURN NEW;
END $$;
CREATE TRIGGER booking_status_time_update BEFORE UPDATE ON booking
    FOR EACH ROW EXECUTE FUNCTION booking_status_time_update();

CREATE FUNCTION touch_trade_attempt_changed_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.changed_at IS NOT DISTINCT FROM OLD.changed_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.changed_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_changed_at BEFORE UPDATE ON trade_attempt
    FOR EACH ROW EXECUTE FUNCTION touch_trade_attempt_changed_at();

CREATE FUNCTION touch_funds_job_changed_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.changed_at IS NOT DISTINCT FROM OLD.changed_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.changed_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_changed_at BEFORE UPDATE ON funds_job
    FOR EACH ROW EXECUTE FUNCTION touch_funds_job_changed_at();

CREATE FUNCTION touch_wallet_backfill_changed_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.changed_at IS NOT DISTINCT FROM OLD.changed_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.changed_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_changed_at BEFORE UPDATE ON wallet_backfill
    FOR EACH ROW EXECUTE FUNCTION touch_wallet_backfill_changed_at();
