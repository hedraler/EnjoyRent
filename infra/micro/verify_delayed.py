"""Two real 15-minute delayed messages. Between invocations no process or credentials are needed."""
import sys,re
from trade_test import *

def exercise(env,mode):
    t=TestLab(env)
    record=t.out/f'armed-{env}.json'
    if mode=='arm':
        if record.exists() and not (t.out/f'delayed-{env}.json').exists():
            raise RuntimeError("Verify previous exercise first")
        if t.wallet()['availableFen']<5000:t.topup()
        pending=t.accept(t.book(unit=2,offset=5,attribution=False)[1])
        path='bookings/'+str(pending['id'])
        moved=t.post(path+'/reschedule','owner',dict(action(pending),startsAt=instant(hours=6)))
        changed=t.post(path+'/reschedule/accept',body=dict(version=moved['version']))
        assert pending['paymentDeadline']==changed['paymentDeadline']
        paid=t.pay(t.accept(t.book(unit=3,offset=7,attribution=False)[1]))
        for item in [pending,paid]:
            wait_for(lambda:t.value("SELECT sent FROM booking_outbox WHERE booking_id=%s",item['id']))
        t.store('armed',unpaid=pending['id'],paid=paid['id'],deadline=pending['paymentDeadline'],clock='actual 15 min')
        print('ARMED',pending['id'],paid['id'],paid['paymentDeadline'])
        return
    assert mode=='check'
    arm=json.loads(record.read_text('utf8'))
    unpaid,paid=arm['unpaid'],arm['paid']
    earlier=[json.loads((t.out/f'{n}-{env}.json').read_text('utf8')) for n in ('booking','rent')]
    ids=[unpaid,paid]+[ex['booking'] for ex in earlier if isinstance(ex.get('booking'),int)]
    results=[]
    for bid in ids:
        wait_for(lambda:t.value("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s AND action='MQ_TIMEOUT_CHECK'",bid)>0,75)
    logs=(lab.LOCAL/env/'logs/trade.log').read_text('utf8',errors='replace')
    for bid in ids:
        checks=t.value("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s AND action='MQ_TIMEOUT_CHECK'",bid)
        messages=re.findall(r"BOOKING_TIMEOUT_RECEIVED id=([A-Za-z0-9_-]+) key=BOOKING_"+str(bid)+r"\s",logs)
        assert messages and checks>=1,(bid,checks)
        b=t.call('bookings/'+str(bid))
        results.append(dict(id=bid,brokerIds=messages,checks=checks,status=b['status'],payment=b['paymentStatus']))
    assert results[0]['status']=='EXPIRED' and results[1]['status']=='PAID' and results[1]['payment']=='PAID'
    assert t.value("SELECT COUNT(*) FROM operation_event WHERE subject_type='BOOKING' AND subject_id=%s AND action='PAYMENT_TIMEOUT'",unpaid)==1
    assert t.value("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=%s",unpaid)==0
    assert t.value("SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=%s AND kind='PAY'",paid)==1
    assert t.cancel(t.call('bookings/'+str(paid)))['paymentStatus']=='REFUNDED'
    assert t.reconcile()
    t.store('delayed',bookings=results,realClock=True)
    print('PASS',env,'delayed messages',ids)
if __name__=='__main__':exercise(*sys.argv[1:])
