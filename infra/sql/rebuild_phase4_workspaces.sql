-- Reconcile read models after disabled producers or a restore. Run on the MySQL primary.
-- Serializable reads hold the matching source rows until these absolute values commit.
SET TRANSACTION ISOLATION LEVEL SERIALIZABLE;
START TRANSACTION;
INSERT INTO owner_booking_summary(booking_id,owner_user_id,status,version)
SELECT b.id,b.owner_user_id,b.status,b.version FROM booking b
ON DUPLICATE KEY UPDATE status=b.status,version=b.version;
INSERT INTO owner_contract_summary(contract_id,owner_user_id,pending_bills,pending_fen)
SELECT s.contract_id,s.owner_user_id,s.pending_bills,s.pending_fen FROM (
  SELECT c.id contract_id,c.owner_user_id,COUNT(b.id) pending_bills,COALESCE(SUM(b.amount_fen),0) pending_fen
  FROM lease_contract c LEFT JOIN rent_bill b ON b.contract_id=c.id AND b.status='PENDING' AND c.status IN ('ACTIVE','ENDED')
  GROUP BY c.id,c.owner_user_id
) s ON DUPLICATE KEY UPDATE pending_bills=s.pending_bills,pending_fen=s.pending_fen;
INSERT INTO creator_reward_summary(reward_id,creator_user_id,net_fen)
SELECT s.id,s.creator_user_id,s.net_fen FROM (
  SELECT r.id,r.creator_user_id,IF(r.status='SETTLED' AND v.reward_id IS NULL,r.net_fen,0) net_fen
  FROM reward_claim r LEFT JOIN reward_reversal v ON v.reward_id=r.id
) s ON DUPLICATE KEY UPDATE net_fen=s.net_fen;
COMMIT;
