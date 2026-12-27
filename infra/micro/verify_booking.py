import sys
from trade_test import *
from verify_wallet import internal

def verify(env):
    t=TestLab(env)
    t.call('admin/overview','admin')
    t.call('admin/settlement-jobs','admin')
    t.call('admin/settlement-jobs','tenant',status=403)
    history=t.call('me/coupons')
    assert any(row['campaignId']==1 for row in history['items'])
    prev=t.post('coupon-campaigns/1/claims')
    issued=t.call('coupon-campaigns/1/claims/'+prev['claimId'])
    assert issued['status']=='SUCCESS'
    assert t.value('SELECT COUNT(*) FROM user_coupon WHERE campaign_id=1')==1
    before=t.wallet()
    sample=t.select(1)
    post=dict(unitId=1,propertyId=1,startsAt=instant(hours=7),requestId=key(),revision=sample['revision']+1)
    t.post('bookings',body=post,status=409)
    data,b=t.book()
    bid=b['id']
    path='bookings/'+str(bid)
    assert t.post('bookings',body=data)['id']==bid
    t.post('bookings',body=dict(data,unitId=2),status=409)
    t.post(path+'/accept',body=action(b),status=403)
    b=t.post(path+'/reschedule',body=dict(action(b),startsAt=instant(hours=9)))
    assert t.post('bookings',body=data)['id']==bid
    (t.drill/'lost-reserve-reply').touch()
    b=t.accept(b)
    assert not (t.drill/'lost-reserve-reply').exists() and b['status']=='ACCEPTED'
    assert b['arrivalReservationId'] and b['source']['arrivalFen']==2000
    assert t.wallet()['frozenFen']==before['frozenFen']+2000
    assert t.value("SELECT COUNT(*) FROM trade_attempt WHERE state='ABORT'")==0
    wait_for(lambda:t.value("SELECT COUNT(*) FROM notice_seen n JOIN operation_event a ON a.id=n.audit_id WHERE a.subject_type='BOOKING' AND a.subject_id=%s AND a.action='ACCEPT'",bid))
    letter=t.value("SELECT n.notice_id FROM notice_seen n JOIN operation_event a ON a.id=n.audit_id WHERE a.subject_type='BOOKING' AND a.subject_id=%s AND a.action='ACCEPT'",bid)
    route='me/business-notices/'+str(letter)
    assert t.call(route)['booking']['id']==bid
    t.call(route,'creator',status=404)
    due=b['paymentDeadline']
    b=t.post(path+'/reschedule','owner',dict(action(b),startsAt=instant(hours=10)))
    b=t.post(path+'/reschedule/accept',body={'version':b['version']})
    assert b['paymentDeadline']==due
    b=t.pay(b)
    assert b['paymentStatus']=='PAID' and b['address']
    assert t.pay(b)['id']==bid
    wait_for(lambda:t.value("SELECT sent FROM booking_outbox WHERE booking_id=%s",bid))
    replay='admin/booking-outbox/BOOKING_'+str(bid)+'/retry'
    t.post(replay,'admin',status=202)
    assert t.call(path)['paymentStatus']=='PAID'
    b=t.cancel(b)
    assert b['status']=='CANCELLED' and b['paymentStatus']=='REFUNDED'
    t.post(replay,'admin',status=202)
    assert t.cancel(b)['status']=='CANCELLED'
    wait_for(lambda:t.wallet()['frozenFen']==before['frozenFen'])
    assert t.wallet()['availableFen']==before['availableFen']
    entries=t.read('SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id',bid)
    assert entries==(('PAY',5000),('REFUND',5000))
    op=t.value("SELECT operation_id FROM inventory_link WHERE kind='BOOK' AND subject=%s",bid)
    wait_for(lambda:t.sql('property',"SELECT phase FROM unit_decision WHERE operation_id=%s",op)==(('RELEASED',),))
    synthetic=dict(operation='CANCEL_'+key(),purpose='BOOK',actor=t.user('tenant'),unit=1,version=sample['revision'])
    for name in ['abort','hold']:
        assert internal(t.client,'property','/internal/inventory/'+name,synthetic).json()['phase']=='RELEASED'
    assert t.reconcile()
    t.store('booking',booking=bid,deposit=entries,amount=2000,once=True,released=True,receipt=letter)

if __name__=='__main__':verify(sys.argv[1])
