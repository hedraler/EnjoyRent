"""Authoritative eligibility, expiry, one ticket against two bills, and full credit."""
import sys,json
from trade_test import *
from verify_coupons import publish,claim

def options(t,bill,size=5):
    data=[]
    page=1
    while True:
        p=t.call(f'me/rent-bills/{bill}/coupon-options?size={size}&page={page}')
        assert p['serverTime'] and p['page']==page
        data.extend(p['items'])
        if len(data)>=p['total']:break
        page+=1
    result={i['ticket']['id']:i for i in data}
    assert len(result)==p['total'] and sum(q['eligible'] for q in data)==p['eligibleCount']
    assert [q['eligible'] for q in data]==sorted([q['eligible'] for q in data],reverse=True)
    assert all(q['reason'] and q['actualDiscountFen']+q['payableFen']+p['creditFen']==p['amountFen'] for q in data)
    return result

def offered(t,unit,amount=300000):
    b=t.book(unit=unit,attribution=False)[1]
    a=t.arrive(t.pay(t.accept(b)))
    return t.invite(a,amount)

def close(t,c):
    iid=c['intentId']
    info=t.call('intents/'+str(iid))
    assert info['status']=='ACTIVE'
    t.post('admin/intents/'+str(iid)+'/end','admin',action(info))
    wait_for(lambda:t.select(c['unitId'])!=None)

def path(b):return f'demo/rent-bills/{b}/pay'
def payment(coupon=None,actual=275000):
    return dict(requestId=key(),couponId=coupon,expectedPaidFen=actual,expectedDepositCredit=True)
def receipts(t,ids):
    facts=t.read("SELECT bill_id,amount_fen,credit_fen,coupon_discount_fen,paid_fen,coupon_id FROM rent_payment WHERE bill_id IN ("+
            ','.join(['%s']*len(ids))+") ORDER BY bill_id",*ids)
    assert len(facts)==len(ids)
    assert all(a==b+c+d for _,a,b,c,d,_ in facts)
    return facts

def verify(env):
    t=TestLab(env)
    t.topup(2)
    foreign=json.loads((t.out/f'issuer-{env}.json').read_text('utf8'))['foreignCoupon']
    same=claim(t,publish(t,name='湖心 · 首期优惠'))['couponId']
    over=claim(t,publish(t,thresholdFen=300001))['couponId']
    non=claim(t,publish(t),role='creator')['couponId']
    applicable=f'me/coupons/{same}/bills'
    t.call(applicable,'creator',status=404)
    first=offered(t,4)
    bill=first['bills'][0]['id']
    assert options(t,bill)[same]['reasonCode']=='BILL_CLOSED'
    t.post(path(bill),body=payment(same),status=409)
    contracts=[t.sign(first),t.sign(offered(t,5))]
    ids=[c['bills'][0]['id'] for c in contracts]
    match=t.call(applicable+'?size=1')
    assert match['total']==2 and match['items'][0]['billId']==ids[1] and match['items'][0]['payableFen']==275000
    assert t.call(applicable+'?size=1&page=2')['items'][0]['billId']==ids[0]
    assert not t.call(f'me/coupons/{foreign}/bills')['items']
    assert options(t,first['bills'][1]['id'])[same]['reasonCode']=='NOT_FIRST'
    rows=options(t,bill)
    assert rows[foreign]['reasonCode']=='OWNER_MISMATCH' and rows[over]['reasonCode']=='BELOW_THRESHOLD'
    assert non not in rows and rows[same]['reasonCode']=='ELIGIBLE'
    for coupon in [foreign,over,non]:t.post(path(bill),body=payment(coupon),status=409)
    short=publish(t,claimEnd=instant(seconds=8),useUntil=instant(seconds=12))
    exp=claim(t,short)['couponId']
    assert options(t,bill)[exp]['eligible']
    wait_for(lambda:t.value("SELECT use_until<=UTC_TIMESTAMP(3) FROM user_coupon WHERE id=%s",exp))
    assert options(t,bill)[exp]['reasonCode']=='EXPIRED'
    assert t.call('me/coupons?status=EXPIRED')['items'][0]['id']==exp
    t.post(path(bill),body=payment(exp),status=409)
    assert not t.value('SELECT count(*) FROM rent_payment WHERE bill_id=%s',bill)
    params=[payment(same),payment(same)]
    with ThreadPoolExecutor(2) as pool:
        results=list(pool.map(lambda i:t.post(path(ids[i]),body=params[i],status=(200,409)),range(2)))
    assert sum(a==409 for a in results)==1
    lost=results.index(409)
    won=1-lost
    assert results[won]['status']=='ACTIVE'
    assert not t.value('SELECT count(*) FROM rent_payment WHERE bill_id=%s',ids[lost])
    assert options(t,ids[lost])[same]['reasonCode']=='USED' and not t.call(applicable)['items']
    assert t.value('SELECT bill_id FROM rent_payment WHERE coupon_id=%s',same)==ids[won]
    with ThreadPoolExecutor(3) as pool:
        replays=list(pool.map(lambda _:t.post(path(ids[won]),body=params[won]),range(3)))
    assert all(c['status']=='ACTIVE' for c in replays)
    t.post(path(ids[lost]),body=dict(payment(None,295000),requestId=params[won]['requestId']),status=409)
    t.post(path(ids[lost]),body=payment(None,295000))
    facts=receipts(t,ids)
    assert sorted(r[4] for r in facts)==[275000,295000]
    for c in contracts:close(t,c)
    free=claim(t,publish(t,thresholdFen=0,discountFen=50000))['couponId']
    third=t.sign(offered(t,6,5000))
    full=third['bills'][0]['id']
    assert options(t,full)[free]['reasonCode']=='FULL_CREDIT'
    assert not t.call(f'me/coupons/{free}/bills')['items']
    t.post(path(full),body=payment(free,0))
    assert receipts(t,[full])==((full,5000,5000,0,0,None),)
    assert t.value('SELECT used_at FROM user_coupon WHERE id=%s',free) is None
    close(t,third)
    final=t.sign(offered(t,6,8000))
    small=final['bills'][0]['id']
    q=options(t,small)[free]
    assert q['eligible'] and q['actualDiscountFen']==3000 and q['payableFen']==0
    t.post(path(small),body=payment(free,0))
    assert receipts(t,[small])==((small,8000,5000,3000,0,free),)
    close(t,final)
    assert t.reconcile()
    t.store('coupon-rules',won=ids[won],rejected=ids[lost],ticket=same,repeats=3,stored=facts,
        actualExpiry=exp,otherOwnerCoupon=foreign,foreignHolderExcluded=non,fullCredit=full,cappedDiscount=small,
        reasons=['BILL_CLOSED','NOT_FIRST','USED','FULL_CREDIT','BELOW_THRESHOLD','OWNER_MISMATCH','EXPIRED','ELIGIBLE'])
    print('PASS',env,'coupon-rules')
if __name__=='__main__':verify(sys.argv[1])
