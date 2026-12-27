"""Prepare or reconcile the two browser journeys, always through official trade routes."""
import sys,json
from trade_test import *
from verify_coupon_rules import offered,close,receipts
from verify_coupons import claim,publish
from coupon_bridge import keys,instance

def prepare(env):
    t=TestLab(env)
    t.topup(2)
    file=t.out/('coupon-fixtures-'+env+'.json')
    fixtures=json.loads(file.read_text('utf8'))['fixtures'] if file.exists() else {}
    for width,unit in [(1440,2),(390,3)]:
        for task,home,amt in [('order',unit,300000),('letter',unit+3,5000)]:
            code=str(width)+task
            if code in fixtures:
                item=fixtures[code]
                old=t.call('contracts/'+str(item['contract']))
                if old['status']=='SIGNED':continue
                if old['status']=='ACTIVE':close(t,old)
            c=t.sign(offered(t,home,amt))
            def lookup():
                rows=t.read("SELECT n.notice_id FROM notice_seen n JOIN operation_event e ON e.id=n.audit_id WHERE e.subject_type='CONTRACT' AND e.subject_id=%s AND e.action='INVITE' AND n.recipient=%s",c['id'],t.user('tenant'))
                return rows[0][0] if rows else None
            notice=wait_for(lookup)
            fixtures[code]=dict(contract=c['id'],booking=c['bookingId'],unit=home,bill=c['bills'][0]['id'],notice=notice)
            lab.write_json(file,dict(fixtures=fixtures,steps=t.client.out))
    t.store('coupon-fixtures',fixtures=fixtures)

def verify(env):
    t=TestLab(env)
    redis=instance(env)
    summary=json.loads((t.out/'coupon-journey/summary.json').read_text('utf8'))
    fixtures=json.loads((t.out/('coupon-fixtures-'+env+'.json')).read_text('utf8'))['fixtures']
    assert len(summary['cases'])==len(summary['journeys'])==2 and not summary['errors']
    details=[]
    for row in summary['journeys']:
        ident,tid,bill=row['campaign'],row['ticket'],row['bill']
        assert t.read("SELECT campaign_id,tenant_user_id FROM user_coupon WHERE id=%s AND used_at IS NOT NULL",tid)==((ident,t.user('tenant')),)
        assert t.read('SELECT total,remaining FROM coupon_campaign WHERE id=%s',ident)==((8,7),)
        assert t.value('SELECT count(*) FROM coupon_claim WHERE campaign_id=%s AND status="SUCCESS"',ident)==1
        k=keys(env,ident)
        assert redis.get(k[1])==b'7' and redis.xpending(k[3],'issuers')['pending']==0
        assert receipts(t,[bill])==((bill,300000,5000,20000,275000,tid),)
        line=fixtures[str(row['width'])+'order']
        assert line['bill']==bill
        for job in ('order','letter'):
            fixture=fixtures[str(row['width'])+job]
            if job=='letter':
                num=fixture['bill']
                assert receipts(t,[num])==((num,5000,5000,0,0,None),)
            c=t.call('contracts/'+str(fixture['contract']))
            if c['status']=='ACTIVE':close(t,c)
            else:assert c['status']=='ENDED'
        details.append(dict(width=row['width'],campaign=ident,bill=bill,coupon=tid,remaining=7,issued=1,paid=275000,credit=5000,discount=20000))
    t.store('coupon-journey-ledger',verified=details,balanced=t.reconcile())
if __name__=='__main__':{'prepare':prepare,'check':verify}[sys.argv[2]](sys.argv[1])
