"""Lease, pay, accounting, replay and approval checks on generated appointments."""
from trade_test import *
from verify_coupons import publish,claim
import sys

def all_lines(t,role='tenant',where=''):
    data=t.call('me/transactions?size=5&page=1'+where,role)
    result=list(data['items'])
    for n in range(2,1+(data['total']+4)//5):
        page=t.call(f'me/transactions?size=5&page={n}'+where,role)
        assert page['netFen']==data['netFen']
        result.extend(page['items'])
    assert len(result)==len(set(r['id'] for r in result))==data['total']
    assert data['incomeFen']==sum(max(r['amountFen'],0) for r in result)
    assert data['expenseFen']==sum(max(-r['amountFen'],0) for r in result)
    assert data['netFen']==sum(r['amountFen'] for r in result)
    return result

def test(env):
    t=TestLab(env)
    t.topup(2)
    t.post('admin/transactions/replay','admin')
    t.post('admin/transactions/replay','tenant',status=403)
    unit=next(i['unitId'] for i in t.call('rent-assistant/inventory')['items'] if i['unitId']<=7 and
        not t.value("SELECT COUNT(*) FROM booking WHERE unit_id=%s AND status IN ('REQUESTED','ACCEPTED','PAID','ARRIVED','REVIEW')",i['unitId']))
    eligible=publish(t)
    coupon=claim(t,eligible)['couponId']
    expensive=claim(t,publish(t,thresholdFen=300001))['couponId']
    data,b=t.book(unit)
    a=t.accept(b)
    p=t.pay(a)
    arrived=t.arrive(p)
    bid=b['id']
    assert t.value("SELECT count(*) FROM reward_claim WHERE booking_id=%s AND kind='ARRIVAL_REWARD'",bid) in (0,1)
    offer=t.invite(arrived)
    assert t.invite(arrived)['id']==offer['id']
    contract=t.sign(offer)
    assert contract['status']=='SIGNED'
    bill=contract['bills'][0]
    path='me/rent-bills/'+str(bill['id'])+'/coupon-options'
    t.call(path,'owner',status=404)
    opts=t.call(path+'?size=50')
    assert opts['amountFen']==300000 and opts['creditFen']==5000
    rows={c['ticket']['id']:c for c in opts['items']}
    assert rows[coupon]['eligible'] and rows[coupon]['actualDiscountFen']==20000 and rows[coupon]['payableFen']==275000
    assert not rows[expensive]['eligible'] and rows[expensive]['reasonCode']=='BELOW_THRESHOLD'
    later=t.call('me/rent-bills/'+str(contract['bills'][1]['id'])+'/coupon-options?size=50')
    assert not later['eligibleCount'] and 'NOT_FIRST' in {o['reasonCode'] for o in later['items']}
    paypath='demo/rent-bills/'+str(bill['id'])+'/pay'
    body=dict(requestId=key(),couponId=coupon,expectedPaidFen=275000,expectedDepositCredit=True)
    t.post(paypath,body=dict(body,couponId=expensive),status=409)
    t.post(paypath,body=dict(body,expectedPaidFen=295000),status=409)
    (t.drill/'after-redeem').touch()
    t.post(paypath,body=body,status=503)
    assert t.value('SELECT used_at FROM user_coupon WHERE id=%s',coupon)==None
    assert t.value('SELECT status FROM booking_payment WHERE booking_id=%s',bid)=='PAID'
    assert not t.value('SELECT COUNT(*) FROM rent_payment WHERE bill_id=%s',bill['id'])
    result=t.post(paypath,body=body)
    assert result['status']=='ACTIVE'
    t.post(paypath,body=body)
    t.post(paypath,body=dict(body,couponId=None,expectedPaidFen=295000),status=409)
    actual=t.read('SELECT amount_fen,credit_fen,coupon_discount_fen,paid_fen,coupon_id FROM rent_payment WHERE bill_id=%s',bill['id'])
    assert actual==((300000,5000,20000,275000,coupon),)
    assert t.value('SELECT status FROM booking_payment WHERE booking_id=%s',bid)=='RENT_CREDIT'
    assert t.value('SELECT count(*) FROM reward_claim WHERE intent_id=%s AND kind="DEAL_REWARD"',contract['intentId'])==1
    assert t.select(unit)==None
    assert t.call('me/coupons?status=USED')['items'][0]['billId']==bill['id']
    assert next(q for q in t.call(path+'?size=50')['items'] if q['ticket']['id']==coupon)['reasonCode']=='USED'
    tenant,owner=[all_lines(t,role,'&origin=DEPOSIT')+all_lines(t,role,'&origin=RENT') for role in ['tenant','owner']]
    for group,net in [(tenant,-280000),(owner,280000)]:
        assert sum(r['amountFen'] for r in group if r['bookingId']==bid)==net
    view=next(i for i in tenant if i['billId']==bill['id'])
    assert t.call('me/transactions/'+str(view['id']))['discountFen']==20000
    t.call('me/transactions/'+str(view['id']),'owner',status=404)
    assert all(i['amountFen']<0 for i in all_lines(t,where='&direction=OUT'))
    assert all(i['amountFen']==0 for i in all_lines(t,'owner','&direction=NEUTRAL&origin=WALLET'))
    s=t.call('me/transactions?month='+instant()[:7])
    assert s['walletReady'] and s['expenseFen']>=280000
    t.call('me/transactions?from=2026-12-07&to=2026-12-01',status=400)
    t.post('admin/transactions/replay','admin')
    t.post('admin/transactions/replay','admin')
    after=all_lines(t)
    assert sorted(v['id'] for v in tenant)==sorted(v['id'] for v in after if v['origin']!='WALLET')
    assert t.reconcile()
    t.store('rent',unit=unit,booking=bid,contract=contract['id'],intent=contract['intentId'],payment=actual,
        tenantNetFen=-280000,ownerNetFen=280000,rollback=True,replay=True,coupon=coupon,entries=len(after))
if __name__=='__main__':test(sys.argv[1])
