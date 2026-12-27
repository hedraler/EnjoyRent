"""End-to-end rejection, stock return, consumer loss and foreign-issuer checks."""
from trade_test import *
from verify_identity import account,issue
from verify_housing import upload
from verify_coupons import campaigns,address,claim,publish,draft
from coupon_bridge import keys,instance
from demo import demo_identity
import sys

def second_owner(t):
    user=account()
    issue(t.client,user)
    t.call('auth/register',None,user,'POST',201)
    def login():
        t.people['second']=t.client.login(user['username'],user['password'])
        return t.people['second']['accessToken']
    token=login()
    uid=t.user('second')
    proof=lambda purpose:upload(t.client,token,purpose)
    body=dict(requestId=key(),legalName='合成核验样本',housing=dict(certificateFileIds=[proof('PROPERTY_OWNERSHIP')],
        certificateNumber='SYN-'+str(uid),propertyLocation='测试园区合成住宅'+str(uid)),
        identityFileIds=[proof('OWNER_IDENTITY'),proof('OWNER_IDENTITY')])
    app=t.post('owner-applications','second',body,201)
    review=dict(approve=True,reason='隔离合成样本核验')
    t.post('admin/owner-applications/%s/review'%app['id'],'admin',dict(review,identityNumber=demo_identity(uid)))
    t.post('admin/housing-applications/%s/review'%app['firstHousing']['id'],'admin',review)
    assert 'OWNER' in t.call('me','second')['roles']
    wait_for(lambda:t.value('SELECT count(*) FROM trade_party WHERE id=%s AND enabled',uid))
    return uid,login

def reject(t,redis,uid,login):
    camp=publish(t,total=2)
    cid=camp['id']
    _,stock,_,stream=keys(t.env,cid)
    route=address(cid)
    endpoint='admin/accounts/%s/status'%uid
    pause=t.drill/'pause-issuer'
    pause.touch(exist_ok=False)
    blocked=None
    try:
        try:
            time.sleep(1)
            receipt=t.post(route,'second')
            assert receipt['status']=='PROCESSING' and redis.get(stock)==b'1'
            blocked=t.call(endpoint,'admin',dict(enabled=False,revision=0,reason='模拟消费前租客失效'),'PUT')
            t.call('me','second',status=401)
        finally:pause.unlink(missing_ok=True)
        wait_for(lambda:t.value('SELECT count(*) FROM coupon_claim WHERE claim_id=%s AND status="FAILED" AND return_stock=1',receipt['claimId']))
        wait_for(lambda:redis.get(stock)==b'2' and not redis.xpending(stream,'issuers')['pending'])
        assert t.value('SELECT remaining FROM coupon_campaign WHERE id=%s',cid)==2
        assert not t.value('SELECT count(*) FROM user_coupon WHERE campaign_id=%s',cid)
    finally:
        if blocked:
            t.call(endpoint,'admin',dict(enabled=True,revision=blocked['revision'],reason='恢复合成账号'),'PUT')
            login()
    result=t.call(route+'/'+receipt['claimId'],'second')
    assert result['status']=='FAILED' and result['reason'] and not result['couponId']
    t.call(route+'/'+receipt['claimId'],'tenant',status=404)
    minted=claim(t,camp,role='tenant')
    assert redis.get(stock)==b'1' and t.value('SELECT remaining FROM coupon_campaign WHERE id=%s',cid)==1
    return dict(campaign=cid,failed=receipt['claimId'],returned=1,issuedAfterReturn=minted['couponId'],stock=1,pending=0)

def restart(t,redis):
    camp=publish(t,total=2,name='春晓 · 到店优惠')
    cid=camp['id']
    route=address(cid)
    _,stock,_,stream=keys(t.env,cid)
    record=runner.path(t.env,'trade')
    before=runner.owned(record).pid
    marker=t.drill/'pause-issuer'
    marker.touch(exist_ok=False)
    try:
        time.sleep(.9)
        accepted=t.post(route)
        assert accepted['status']=='PROCESSING' and redis.get(stock)==b'1'
        assert redis.xlen(stream)==1 and not t.value('SELECT count(*) FROM coupon_claim WHERE campaign_id=%s',cid)
        runner.check()
        runner.stop(record)
    finally:
        marker.unlink(missing_ok=True)
        runner.start(t.env,'trade')
    after=runner.owned(record).pid
    assert after!=before
    receipt=claim(t,camp)
    assert receipt['claimId']==accepted['claimId']
    wait_for(lambda:not redis.xpending(stream,'issuers')['pending'])
    assert t.value('SELECT count(*) FROM user_coupon WHERE campaign_id=%s',cid)==1
    assert redis.get(stock)==b'1' and t.value('SELECT remaining FROM coupon_campaign WHERE id=%s',cid)==1
    return dict(campaign=cid,claim=receipt['claimId'],ticket=receipt['couponId'],stock=1,pending=0,pids=[before,after])

def verify(env, output=None):
    t=TestLab(env)
    if output is not None:t.out=output
    redis=instance(env)
    uid,login=second_owner(t)
    returned=reject(t,redis,uid,login)
    wait_for(lambda:t.value('SELECT enabled FROM trade_party WHERE id=%s',uid))
    other=t.post(campaigns,'second',draft(name='星湖 · 新客见面礼'))
    path=campaigns+'/'+str(other['id'])
    t.post(path+'/publish','owner',status=(403,404))
    opened=t.post(path+'/publish?version='+str(other['version']),'second')
    foreign=claim(t,opened)
    resume=restart(t,redis)
    t.store('issuer',otherOwner=uid,foreignCoupon=foreign['couponId'],rejection=returned,resume=resume)
    print('PASS',env,'issuer')
if __name__=='__main__':verify(sys.argv[1])
