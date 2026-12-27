CREATE FUNCTION reject_history_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append only', TG_TABLE_NAME USING ERRCODE='23514';
END $$;

CREATE TRIGGER wallet_entry_no_update BEFORE UPDATE ON wallet_entry
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER wallet_entry_no_delete BEFORE DELETE ON wallet_entry
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER wallet_transaction_no_update BEFORE UPDATE ON wallet_transaction
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER wallet_transaction_no_delete BEFORE DELETE ON wallet_transaction
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_update BEFORE UPDATE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE TRIGGER operation_event_no_delete BEFORE DELETE ON operation_event
    FOR EACH ROW EXECUTE FUNCTION reject_history_change();

CREATE FUNCTION touch_wallet_account_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.updated_at IS NOT DISTINCT FROM OLD.updated_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.updated_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_updated_at BEFORE UPDATE ON wallet_account
    FOR EACH ROW EXECUTE FUNCTION touch_wallet_account_updated_at();

CREATE FUNCTION touch_wallet_command_changed_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.changed_at IS NOT DISTINCT FROM OLD.changed_at AND NEW IS DISTINCT FROM OLD THEN
        NEW.changed_at := statement_timestamp();
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER touch_changed_at BEFORE UPDATE ON wallet_command
    FOR EACH ROW EXECUTE FUNCTION touch_wallet_command_changed_at();
