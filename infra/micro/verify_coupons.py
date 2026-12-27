"""Coupon admission, reclaim, server-authoritative payment and cash movement tests."""
import sys
from trade_test import *
from coupon_bridge import keys,instance

def draft(**override):
    obj=dict(name="云栖 · 首月租金减免",thresholdFen=300000,discountFen=20000,total=20,claimStart=instant(minutes=-2),
            claimEnd=instant(hours=4),useUntil=instant(days=15))
    return dict(obj,**override)
campaigns='owner/coupon-campaigns'
def publish(t,**kw):
    item=t.post(campaigns,'owner',draft(**kw))
    return t.post(campaigns+'/'+str(item['id'])+'/publish?version='+str(item['version']),'owner')
def address(ident):return f'coupon-campaigns/{ident}/claims'
def claim(t,campaign,expected='SUCCESS',role='tenant'):
    path=address(campaign['id'])
    result=t.post(path,role)
    assert result['status']=='PROCESSING'
    def lookup():
        outcome=t.call(path+'/'+result['claimId'],role)
        if outcome['status']!='PROCESSING':
            assert outcome['status']==expected
            return outcome
    return wait_for(lookup)
def gate_tests(env, output=None):
    t=TestLab(env)
    if output is not None:t.out=output
    redis=instance(env)
    t.post(campaigns,'tenant',draft(),403)
    t.post(campaigns,'owner',draft(discountFen=0),400)
    t.post(campaigns,'owner',draft(claimStart=instant(days=6)),400)
    first=t.post(campaigns,'owner',draft())
    path=campaigns+'/'+str(first['id'])
    second=t.call(path,'owner',draft(version=first['version'],name="云栖 · 租房好礼"),'PUT')
    t.call(path,'owner',draft(version=first['version']),'PUT',409)
    t.post(path+'/publish?version='+str(first['version']),'owner',status=409)
    t.post(path+'/publish','owner',status=409)
    (t.drill/'coupon-prepare').touch()
    t.post(path+'/publish?version='+str(second['version']),'owner',status=503)
    assert t.value('SELECT status FROM coupon_campaign WHERE id=%s',first['id'])=='PREPARING'
    opened=t.post(path+'/publish','owner')
    assert opened['stage']=='AVAILABLE' and opened['processing']==0
    ident=opened['id'];route=address(ident)
    public=t.call('coupon-campaigns?size=2&focus='+str(ident),None)
    assert any(a['id']==ident for a in public['items']) and not public['claims']
    t.post(route,None,status=401)
    t.post(path+'/stop','tenant',status=403)
    (t.drill/'pause-issuer').touch()
    try:
        time.sleep(.8)
        with ThreadPoolExecutor(12) as pool:
            requests=list(pool.map(lambda _:t.post(route),range(12)))
        assert len({q['claimId'] for q in requests})==1 and all(q['status']=='PROCESSING' for q in requests)
        assert t.call('coupon-campaigns')['claims'][str(ident)]['status']=='PROCESSING'
        assert t.call(campaigns,'owner')['items'][0]['processing']==1
        stopped=t.post(path+'/stop','owner')
        assert stopped['status']=='STOPPED'
        (t.drill/'coupon-ack').touch()
    finally:
        (t.drill/'pause-issuer').unlink(missing_ok=True)
    receipt=claim(t,opened)
    k=keys(env,ident)
    wait_for(lambda:redis.xpending(k[3],'issuers')['pending']==1)
    wait_for(lambda:redis.xpending(k[3],'issuers')['pending']==0)
    assert t.value("SELECT count(*) FROM user_coupon WHERE campaign_id=%s",ident)==1
    sms=t.call(route+'/'+receipt['claimId'])
    assert sms['couponId']==receipt['couponId']
    # Remove one simulated stock key only, while retaining a reversible copy.
    other=publish(t,total=4)
    applied=claim(t,other);oid=other['id']
    target=keys(env,oid)
    assert redis.get(target[1])==b'3'
    redis.rename(target[1],target[1]+':drill:'+key())
    listings=t.call('coupon-campaigns')
    assert next(a for a in listings['items'] if a['id']==oid)['state']=='PAUSED'
    fixed=t.post(campaigns+'/'+str(oid)+'/reconcile','owner')
    assert fixed['remaining']==3 and fixed['accepting']==3 and fixed['processing']==0
    assert claim(t,other)==applied
    upcoming=publish(t,claimStart=instant(minutes=10))
    assert t.post(address(upcoming['id']))['status']=='UPCOMING'
    assert t.call('me/coupons')['total']>=3
    assert t.call('properties/1/coupons',None)
    assert t.call('coupon-campaigns',None)['claims']=={}
    t.store('gates',published=ident,stock=19,reclaimed=True,claim=receipt['couponId'],repaired=oid,preserved=3,duplicateCount=12)
if __name__=='__main__':gate_tests(sys.argv[1])
