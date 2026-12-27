"""Recovery receipts and append-only guards. The old and the source rehearsal databases are read only."""
from collections import defaultdict
import json
import sys
import pymysql
import lab
import runner
from cutover import OUTPUT, read, snapshot_database, digest
from trade_test import TestLab, wait_for
from verify_cutover import save


def expect_no_change(c,table,ident):
    for query in (f'UPDATE {table} SET id=id WHERE id=%s',f'DELETE FROM {table} WHERE id=%s'):
        try:c.execute(query,(ident,))
        except pymysql.MySQLError as e:
            if e.args[0]!=1644:raise
        else:raise RuntimeError('Guard did not reject '+query.split()[0]+' '+table)


def guards(name,service):
    verified=[]
    with lab.connect(name) as db,db.cursor() as c:
        db.begin()
        try:
            c.execute("""INSERT INTO operation_event(id,actor_kind,subject_type,subject_id,action,detail)
                       VALUES(-120003,'SYSTEM','CHECK',1,'CHECK','rollback-only')""")
            expect_no_change(c,'operation_event',-120003)
            verified.append('operation_event')
            for table in {'trade':['deposit_transaction','deposit_entry','rent_payment'],
                          'wallet':['wallet_transaction','wallet_entry']}.get(service,[]):
                c.execute(f'SELECT id FROM {table} ORDER BY id LIMIT 1')
                expect_no_change(c,table,c.fetchone()[0])
                verified.append(table)
            if service=='trade':
                c.execute("SELECT status_changed_at FROM booking WHERE id=1")
                stamp=c.fetchone()[0]
                c.execute("UPDATE booking SET version=version+1 WHERE id=1")
                c.execute("SELECT status_changed_at FROM booking WHERE id=1")
                assert c.fetchone()[0]==stamp
                c.execute("UPDATE booking SET status='REQUESTED' WHERE id=1")
                c.execute("SELECT status_changed_at FROM booking WHERE id=1")
                assert c.fetchone()[0]>stamp
            if service=='message':
                c.execute("SELECT notice_id FROM business_notice_entry WHERE read_at IS NULL AND display_title<>'' AND display_intro<>'' LIMIT 1")
                notice=c.fetchone()[0]
                c.execute("UPDATE notification SET read_at=NOW(3) WHERE id=%s",(notice,))
                c.execute("SELECT read_at FROM business_notice_entry WHERE notice_id=%s",(notice,))
                assert c.fetchone()[0]
        finally:db.rollback()
    return verified


def conservation(t):
    checks={
        'globalWallet':('wallet','SELECT COALESCE(SUM(available_fen+frozen_fen),0) FROM wallet_account'),
        'postings':('wallet',"""SELECT COUNT(*) FROM (
            SELECT t.id FROM wallet_transaction t LEFT JOIN wallet_entry e ON t.id=e.transaction_id
            GROUP BY t.id HAVING COUNT(e.id)<>2 OR SUM(e.delta_fen)<>0) p"""),
        'accounts':('wallet',"""SELECT COUNT(*) FROM (
            SELECT a.id FROM wallet_account a LEFT JOIN wallet_entry e ON a.id=e.account_id GROUP BY a.id
            HAVING MAX(a.available_fen)<>SUM(CASE WHEN e.bucket='AVAILABLE' THEN e.delta_fen ELSE 0 END)
                OR MAX(a.frozen_fen)<>SUM(CASE WHEN e.bucket='FROZEN' THEN e.delta_fen ELSE 0 END)) p"""),
        'holds':('wallet',"""SELECT COUNT(*) FROM (
            SELECT a.id FROM wallet_account a LEFT JOIN wallet_reservation r ON a.id=r.account_id GROUP BY a.id
            HAVING MAX(a.frozen_fen)<>SUM(CASE WHEN r.status='RESERVED' THEN r.amount_fen ELSE 0 END)) p"""),
        'payments':('trade','SELECT count(*) FROM rent_payment WHERE amount_fen<>credit_fen+coupon_discount_fen+paid_fen'),
        'transfers':('trade',"""SELECT count(*) FROM deposit_transaction d LEFT JOIN deposit_entry e ON e.transaction_id=d.id
             WHERE e.id IS NULL OR d.amount_fen<>e.amount_fen OR d.kind<>e.kind OR e.from_id=e.to_id"""),
        'stock':('trade',"""SELECT count(*) FROM coupon_campaign c WHERE remaining<0 OR remaining>total
             OR total-remaining<>(SELECT COUNT(*) FROM user_coupon u WHERE c.id=u.campaign_id)"""),
        'readSync':('message',"""SELECT count(*) FROM business_notice_entry e LEFT JOIN notification n ON n.id=e.notice_id
             WHERE n.id IS NULL OR n.user_id<>e.user_id OR (n.read_at IS NULL)<>(e.read_at IS NULL) OR n.read_at<>e.read_at"""),
        'duplicateEntries':('trade','SELECT count(*) FROM (SELECT request_id,tenant_user_id FROM rent_payment GROUP BY request_id,tenant_user_id HAVING COUNT(*)>1) x')}
    results={k:int(t.sql(service,sql)[0][0]) for k,(service,sql) in checks.items()}
    assert not any(results.values()),results
    return results
def verify():
    if not runner.restored('exercise'):raise RuntimeError('Start the verified alternate destination')
    state=read('after')
    t=TestLab('exercise')
    t.env='exercise_after'
    sessions=lab.admin("""SELECT PROCESSLIST_USER,PROCESSLIST_DB,COUNT(*) FROM performance_schema.threads
        WHERE PROCESSLIST_DB LIKE 'ms\\_exercise\\_%' GROUP BY PROCESSLIST_USER,PROCESSLIST_DB;""")
    active={k:int(n) for line in sessions.splitlines() for k,s,n in [line.split('\t')] if k==s}
    expected={'ms_exercise_after_'+s for s in lab.SERVICES}
    assert set(active)==expected,active
    proof={}
    for service in lab.SERVICES:
        proof[service]=guards('ms_exercise_after_'+service,service)
        if state['db'][service]!=snapshot_database('ms_exercise_'+service):
            raise RuntimeError('Frozen source changed after cutover: '+service)
    write=json.loads((OUTPUT/'write-set.json').read_text('utf8'))
    old=json.loads((OUTPUT/'quiescent.json').read_text('utf8'))
    rent=json.loads((OUTPUT.parent/'04/rent-exercise.json').read_text('utf8'))
    assert t.call('posts/'+str(write['post']))['photoFileIds']==[write['photo']]
    assert write['post'] in [r['id'] for r in t.call('posts?q=绿植')['items']]
    c=t.client.request('photo',f"/api/files/{write['photo']}/content",200,t.people['tenant']['accessToken'])
    import hashlib
    assert hashlib.sha256(c.content).hexdigest()==t.sql('user','SELECT sha256 FROM file_object WHERE id=%s',write['photo'])[0][0]
    assert not t.sql('promotion','SELECT 1 FROM user_follow WHERE follower_user_id=%s AND followed_user_id=%s',*write['deletedRelationship'])
    route=f"conversations/{write['conversation']}/messages"
    assert sum(m['id']==write['message'] for m in t.call(route,'creator')['items'])==1
    b=t.call('bookings/'+str(rent['booking']))
    assert b['status']=='ARRIVED' and b['paymentStatus']=='RENT_CREDIT'
    assert t.call('contracts/'+str(rent['contract']))['status']=='ACTIVE'
    payment=t.read('SELECT request_id,bill_id,coupon_id,paid_fen FROM rent_payment')
    assert len(payment)==1
    rid,bill,coupon,paid=payment[0]
    response=t.post(f'demo/rent-bills/{bill}/pay',body=dict(requestId=rid,couponId=coupon,expectedPaidFen=paid,expectedDepositCredit=True))
    assert response['status']=='ACTIVE' and t.value('SELECT count(*) FROM rent_payment')==1
    assert t.call('me/coupons?status=USED')['items'][0]['billId']==bill
    assert t.call('me/transactions')['netFen']==rent['tenantNetFen']
    campaigns=t.call('owner/coupon-campaigns','owner')['items']
    for number,total,remaining in old['coupons']:
        row=next(c for c in campaigns if c['id']==number)
        assert row['remaining']==remaining and row['processing']==0
    assert t.reconcile()
    wallet=t.wallet()
    assert all(wallet[k]==old[k] for k in ['availableFen','frozenFen'])
    for event in state['db']['trade']['tables']['domain_event_outbox']['rows']:
        t0=state['db']['trade']['tables']['domain_event_outbox']
        e=dict(zip(t0['columns'],event))
        if e['status']=='PENDING':
            assert t.value("SELECT count(*) FROM domain_event_outbox WHERE event_id=%s AND deliver_at=%s",e['event_id'],e['deliver_at'])==1
    checks=conservation(t)
    save(t,'restore-http',databases=active,guards=proof,updateAndDeleteRejected=2*sum(map(len,proof.values())),
         timestampGuard=True,readTrigger=True,unchangedSource=True,photoHash=True,deletedStillAbsent=True,
         post=write['post'],message=write['message'],booking=b['id'],bill=bill,coupon=coupon,paidFen=paid,
         frozenFen=wallet['frozenFen'],availableFen=wallet['availableFen'],mismatches=checks,replayCount=1)
    print('Verified restored target, sole payment and negative tests')
if __name__=='__main__':verify()
