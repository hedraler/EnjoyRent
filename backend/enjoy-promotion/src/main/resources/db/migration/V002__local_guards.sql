SET NAMES utf8mb4;

CREATE TRIGGER IF NOT EXISTS operation_event_no_update BEFORE UPDATE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS operation_event_no_delete BEFORE DELETE ON operation_event FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='operation events are append only';

CREATE TRIGGER IF NOT EXISTS trg_community_post_allocate BEFORE INSERT ON community_post FOR EACH ROW
SET NEW.rank_version = (SELECT NEW.rank_version FROM maintenance_gate WHERE resource_name='community_post' FOR SHARE);
