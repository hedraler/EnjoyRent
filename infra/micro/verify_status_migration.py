"""Exercise the original pre-status-column upgrade in a new empty, non-runtime schema."""
import hashlib
import secrets
import lab
import runner
from checkpoint import EVIDENCE

def test():
    runner.check()
    name='ms_exercise_times_'+secrets.token_hex(6)
    sql=(lab.ROOT/'infra/sql/migrate_owner_intent_filters.sql').read_text('utf8')
    lab.admin(f"CREATE DATABASE {name} DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;")
    result=lab.admin("""
    SET time_zone='+00:00';
    CREATE TABLE booking(id BIGINT PRIMARY KEY,owner_user_id BIGINT,property_id BIGINT,status VARCHAR(24),
            version BIGINT DEFAULT 0,created_at TIMESTAMP(3),arrived_at TIMESTAMP(3) NULL);
    CREATE TABLE booking_payment(booking_id BIGINT PRIMARY KEY,paid_at TIMESTAMP(3));
    CREATE TABLE operation_event(id BIGINT PRIMARY KEY,subject_id BIGINT,subject_type VARCHAR(20),
            action VARCHAR(40),created_at TIMESTAMP(3));
    INSERT INTO booking(id,owner_user_id,property_id,status,created_at) VALUES(1,2,3,'REVIEW','2025-01-01 08:00:00');
    INSERT INTO operation_event VALUES
        (1,1,'BOOKING','SIMULATED_PAY','2025-01-02 08:00:00'),
        (2,1,'BOOKING','EXPLANATION','2025-01-03 08:00:00'),
        (3,1,'BOOKING','EXPLANATION','2025-01-04 08:00:00'),
        (4,1,'BOOKING','MQ_TIMEOUT_CHECK','2025-01-05 08:00:00');
    """+sql+"""
    SELECT status_changed_at FROM booking WHERE id=1;
    UPDATE booking SET status='REVIEW',version=version+1 WHERE id=1;
    SELECT status_changed_at FROM booking WHERE id=1;
    UPDATE booking SET status='ARRIVED',arrived_at=UTC_TIMESTAMP(3) WHERE id=1;
    SELECT status_changed_at=arrived_at FROM booking WHERE id=1;
    INSERT INTO booking(id,owner_user_id,property_id,status,created_at) VALUES(2,2,4,'REQUESTED','2025-01-01 08:10:12');
    SELECT status_changed_at=created_at FROM booking WHERE id=2;
    """,name).splitlines()
    assert result==['2025-01-03 08:00:00.000']*2+['1','1']
    lab.write_json(EVIDENCE.parent/'06'/(name+'.json'),dict(schema=name,file='migrate_owner_intent_filters.sql',
        sha256=hashlib.sha256(sql.encode()).hexdigest(),passed=True,observedUtc=result[:2],update=True,insert=True))
    print('Legacy status time upgrade passed on',name)

if __name__=='__main__':
    if not __debug__:raise RuntimeError('Enable assertions')
    test()
