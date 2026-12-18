-- 已有库执行一次。在一段受控的预约写入窗口内安装触发器并回填，再启动新版查询。
ALTER TABLE booking ADD COLUMN status_changed_at TIMESTAMP(3) NULL DEFAULT NULL AFTER created_at,
 ADD INDEX idx_booking_property_change(owner_user_id,property_id,status_changed_at DESC,id DESC);
CREATE TRIGGER IF NOT EXISTS booking_status_time_insert BEFORE INSERT ON booking FOR EACH ROW
 SET NEW.status_changed_at = NEW.created_at;
CREATE TRIGGER IF NOT EXISTS booking_status_time_update BEFORE UPDATE ON booking FOR EACH ROW
 SET NEW.status_changed_at = IF(NEW.status <> OLD.status, CURRENT_TIMESTAMP(3), COALESCE(OLD.status_changed_at, NEW.status_changed_at));

-- 先归并能确定目标状态的审计。连续的核查补充不构成新的状态变化。
WITH facts AS (
 SELECT e.subject_id, e.created_at, e.id, e.action,
 CASE e.action WHEN 'CREATE' THEN 'REQUESTED' WHEN 'ACCEPT' THEN 'ACCEPTED'
   WHEN 'SIMULATED_PAY' THEN 'PAID' WHEN 'CANCEL' THEN 'CANCELLED'
   WHEN 'LATE_CANCEL_REVIEW' THEN 'REVIEW' WHEN 'EXPLANATION' THEN 'REVIEW'
   WHEN 'PAYMENT_TIMEOUT' THEN 'EXPIRED' WHEN 'VERIFY_ARRIVAL' THEN 'ARRIVED'
   WHEN 'REVIEW_ARRIVED' THEN 'ARRIVED' WHEN 'REVIEW_NO_SHOW' THEN 'NO_SHOW'
   WHEN 'REVIEW_REFUND' THEN IF(b.arrived_at IS NOT NULL AND b.arrived_at<=e.created_at,'ARRIVED','CANCELLED')
 END AS new_state
 FROM operation_event e JOIN booking b ON b.id=e.subject_id WHERE e.subject_type='BOOKING'
), transitions AS (
 SELECT facts.*,LAG(new_state) OVER(PARTITION BY subject_id ORDER BY id) AS prior_state
 FROM facts WHERE new_state IS NOT NULL
), verified AS (
 SELECT subject_id,MAX(created_at) AS changed FROM transitions
 WHERE NOT (new_state <=> prior_state) AND (action<>'EXPLANATION' OR prior_state IN ('ARRIVED','PAID'))
 GROUP BY subject_id
)
UPDATE booking b LEFT JOIN verified v ON v.subject_id=b.id LEFT JOIN booking_payment p ON p.booking_id=b.id
SET b.status_changed_at=GREATEST(b.created_at,COALESCE(b.arrived_at,b.created_at),
 COALESCE(p.paid_at,b.created_at),COALESCE(v.changed,b.created_at))
WHERE b.status_changed_at IS NULL;

ALTER TABLE booking MODIFY status_changed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3);
