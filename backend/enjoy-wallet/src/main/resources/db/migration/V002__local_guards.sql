SET NAMES utf8mb4;

CREATE TRIGGER IF NOT EXISTS wallet_entry_no_update BEFORE UPDATE ON wallet_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet entries are append only';

CREATE TRIGGER IF NOT EXISTS wallet_entry_no_delete BEFORE DELETE ON wallet_entry FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet entries are append only';

CREATE TRIGGER IF NOT EXISTS wallet_transaction_no_update BEFORE UPDATE ON wallet_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet transactions are append only';

CREATE TRIGGER IF NOT EXISTS wallet_transaction_no_delete BEFORE DELETE ON wallet_transaction FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='wallet transactions are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_update BEFORE UPDATE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_delete BEFORE DELETE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';
