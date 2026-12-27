SET NAMES utf8mb4;

CREATE TRIGGER IF NOT EXISTS booking_status_time_insert BEFORE INSERT ON booking FOR EACH ROW
 SET NEW.status_changed_at = NEW.created_at;

CREATE TRIGGER IF NOT EXISTS booking_status_time_update BEFORE UPDATE ON booking FOR EACH ROW
 SET NEW.status_changed_at = IF(NEW.status <> OLD.status, CURRENT_TIMESTAMP(3), COALESCE(OLD.status_changed_at, NEW.status_changed_at));

CREATE TRIGGER IF NOT EXISTS deposit_transaction_no_update BEFORE UPDATE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';

CREATE TRIGGER IF NOT EXISTS deposit_transaction_no_delete BEFORE DELETE ON deposit_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit transactions are append only';

CREATE TRIGGER IF NOT EXISTS deposit_entry_no_update BEFORE UPDATE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';

CREATE TRIGGER IF NOT EXISTS deposit_entry_no_delete BEFORE DELETE ON deposit_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='deposit entries are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_update BEFORE UPDATE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_delete BEFORE DELETE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS rent_payment_no_update BEFORE UPDATE ON rent_payment FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rent payments are append only';

CREATE TRIGGER IF NOT EXISTS rent_payment_no_delete BEFORE DELETE ON rent_payment FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='rent payments are append only';
