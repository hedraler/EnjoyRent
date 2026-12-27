"""Lifecycle boundaries. Only generated lab fixtures get synthetic timestamps."""
from trade_test import *
from verify_housing import upload
import sys

def verify(env):
    t=TestLab(env)
    proofs={r:upload(t.client,t.people[r]['accessToken'],'LEASE_EVIDENCE') for r in ('admin','tenant','owner')}
    if t.wallet()['availableFen']<10000:t.topup()
    def paid(unit,hours=6,tracked=False):
        return t.pay(t.accept(t.book(unit=unit,offset=hours,attribution=tracked)[1]))
    def review(b,result,files,status=200):
        return t.post(f"admin/bookings/{b['id']}/review",'admin',dict(action(b),outcome=result,evidenceFileIds=files),status)
    late=t.cancel(paid(4,1))
    assert late['status']=='REVIEW' and late['paymentStatus']=='PAID'
    assert review(late,'REFUND',[])['paymentStatus']=='REFUNDED'
    missed=paid(5)
    bid=missed['id']
    path=f'bookings/{bid}/explanations'
    t.post(path,'owner',action(missed),409)
    assert t.alter("UPDATE booking SET starts_at=NOW(3)-INTERVAL 32 MINUTE WHERE id=%s AND status='PAID'",bid)==1
    viewed=t.post(path,'owner',action(missed))
    assert viewed['status']=='REVIEW'
    seen="""SELECT n.audit_id FROM notice_seen n JOIN operation_event a ON a.id=n.audit_id
            WHERE a.subject_type='BOOKING' AND a.subject_id=%s AND n.recipient=%s AND a.action='EXPLANATION'"""
    key=wait_for(lambda:t.read(seen,bid,t.user('tenant')))[0][0]
    proof=[proofs['admin']]
    review(viewed,'NO_SHOW',proof,409)
    # Even an old report must wait the full window after visibility.
    assert t.alter("UPDATE booking SET no_show_reported_at=NOW(3)-INTERVAL 51 HOUR,starts_at=NOW(3)-INTERVAL 52 HOUR WHERE id=%s AND status='REVIEW'",bid)==1
    review(viewed,'NO_SHOW',proof,409)
    assert t.alter("UPDATE notice_seen SET visible_at=NOW(3)-INTERVAL 49 HOUR WHERE audit_id=%s AND recipient=%s",key,t.user('tenant'))==1
    review(viewed,'NO_SHOW',[],409)
    assert review(viewed,'NO_SHOW',proof)['paymentStatus']=='COMPENSATED'
    assert t.read("SELECT user_id,amount_fen FROM personal_entry WHERE booking_id=%s AND kind='COMPENSATE' ORDER BY amount_fen",bid)==((t.user('tenant'),0),(t.user('owner'),5000))
    # Same tenant/verified legal owner as the previously settled visit.
    arrived=t.arrive(paid(1,tracked=True))
    assert t.value("SELECT COUNT(*) FROM reward_claim WHERE booking_id=%s AND kind='ARRIVAL_REWARD'",arrived['id'])==0
    assert t.alter("UPDATE booking SET arrived_at=NOW(3)-INTERVAL 8 DAY WHERE id=%s AND status='ARRIVED'",arrived['id'])==1
    wait_for(lambda:t.value("SELECT status FROM booking_payment WHERE booking_id=%s",arrived['id'])=='REFUNDED')
    assert t.value("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=%s AND kind='REFUND'",arrived['id'])==1
    other=t.arrive(paid(6))
    intent=t.post(f"bookings/{other['id']}/intent",'owner',action(other))
    iid=intent['id']
    def confirm(role,file,expected=200):
        return t.post(f'intents/{iid}/confirm',role,dict(version=intent['version'],signed=True,firstRentPaid=True,evidenceFileIds=[file]),expected)
    confirm('tenant',proofs['owner'],400)
    intent=confirm('tenant',proofs['tenant'])
    assert intent['tenantConfirmed'] and not intent['ownerConfirmed'] and intent['status']=='DRAFT'
    assert not t.call('intents/'+str(iid),'owner')['tenantEvidence']
    intent=confirm('owner',proofs['owner'])
    assert intent['ownerConfirmed'] and intent['status']=='REVIEW'
    assert not t.call('intents/'+str(iid))['ownerEvidence']
    accepted=t.post(f'admin/intents/{iid}/review','admin',dict(action(intent),approve=True))
    assert accepted['status']=='ACTIVE'
    assert t.call('bookings/'+str(other['id']))['paymentStatus']=='RENT_CREDIT'
    ended=t.post(f'admin/intents/{iid}/end','admin',action(accepted))
    assert ended['status']=='ENDED'
    wait_for(lambda:t.value("SELECT COUNT(*) FROM inventory_link WHERE kind IN ('INTENT','LEASE') AND subject=%s AND wanted='RELEASED' AND applied=revision",iid)==2)
    assert t.reconcile()
    t.store('boundary',late=late['id'],noShow=bid,guardHours=48,guardSource='notice_seen',compensationFen=5000,refund=arrived['id'],
            noSecondArrival=True,offlineIntent=iid,checks='owner and tenant separate evidence',offlineFinal='ENDED',
            clock='only generated starts_at, arrived_at, no_show_reported_at and notice_seen.visible_at advanced')
    print('PASS',env,'late cancel, visible 48h, 7d refund, 30d deduplication, offline')
if __name__=='__main__':verify(sys.argv[1])
