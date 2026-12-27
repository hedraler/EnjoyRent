INSERT INTO owner_booking_summary(booking_id,owner_user_id,status,version)
SELECT id,owner_user_id,status,version FROM booking WHERE TRUE
ON DUPLICATE KEY UPDATE status=VALUES(status),version=VALUES(version);

INSERT INTO owner_contract_summary(contract_id,owner_user_id,pending_bills,pending_fen)
SELECT c.id,c.owner_user_id,COUNT(b.id),COALESCE(SUM(b.amount_fen),0)
FROM lease_contract c LEFT JOIN rent_bill b
 ON c.id=b.contract_id AND b.status='PENDING' AND c.status IN ('ACTIVE','ENDED')
GROUP BY c.id,c.owner_user_id
ON DUPLICATE KEY UPDATE pending_bills=VALUES(pending_bills),pending_fen=VALUES(pending_fen);
