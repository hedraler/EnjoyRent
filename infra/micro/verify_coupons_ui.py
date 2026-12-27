"""CouponBrowserScenario on two synthetic tenants. All admission and payment calls hit test."""
import json
from browser_lab import run
from scenario_data import grant_owner, Home, accepted, pay, arrive, contract
from trade_test import instant

def test(t):
    fixtures=[]
    homes=[]
    for width,key in ((1440,'wide'),(390,'small')):
        owner,tenant='host_'+key,'guest_'+key
        t.add(owner)
        t.add(tenant)
        h=Home(t,owner,'朝南一居','明月里',housing=grant_owner(t,owner))
        homes.append(h)
        booking=accepted(t,owner,tenant,h.units[0],instant(hours=2))
        checked=arrive(t,owner,tenant,pay(t,tenant,booking))
        invite=contract(t,owner,tenant,checked)
        signed=t.post('contracts/%s/sign'%invite['id'],tenant,dict(version=invite['version'],bodySha256=invite['bodySha256']))
        fixtures.append(dict(width=width,owner=t.names[owner],tenant=t.names[tenant],home=h.id,unit=h.units[0],
                             contract=signed['id'],bill=signed['bills'][0]['id']))
    t.report['bills']=[f['bill'] for f in fixtures]
    t.browser('coupons-live',(24200,),dict(COUPON_FIXTURES=json.dumps(fixtures),COUPON_PASSWORD=t.secret))
    payments=[]
    for f,h in zip(fixtures,homes,strict=True):
        rows=t.read("""SELECT p.coupon_id,p.amount_fen,p.credit_fen,p.coupon_discount_fen,p.paid_fen,u.campaign_id
            FROM rent_payment p JOIN user_coupon u ON u.id=p.coupon_id
            WHERE p.bill_id=%s AND u.used_at IS NOT NULL""",f['bill'])
        assert len(rows)==1 and rows[0][1:5]==(300000,5000,20000,275000)
        cid=rows[0][-1]
        assert t.value("SELECT COUNT(*) FROM user_coupon WHERE campaign_id=%s",cid)==1
        assert t.value("SELECT status FROM coupon_campaign WHERE id=%s",cid)=='STOPPED'
        payments.append(dict(width=f['width'],bill=f['bill'],amounts=rows[0][1:5],coupon=rows[0][0],campaign=cid))
        h.publication(False)
    assert t.value("SELECT COUNT(*) FROM domain_event_outbox WHERE event_type LIKE 'COUPON%%'")==0
    assert len(t.report['browser']['captures'])==2
    net=json.loads((t.proof/'network.json').read_text('utf8'))
    assert not [r for r in net['records'] if r['status']>=400]
    assert t.reconcile()
    t.report.update(payments=payments,responses=len(net['records']),lostPollRecovered=2,domainCouponEvents=0)
if __name__=='__main__':run('coupons',test)
