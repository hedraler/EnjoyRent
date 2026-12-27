"""Five distinct approved properties, tenant orders, real notices, private evidence and payments."""
from datetime import datetime, timezone, timedelta
import json
from browser_lab import run
from scenario_data import grant_owner, Home, accepted, pay, arrive, contract
from trade_test import action, instant, wait_for

def test(t):
    owner=t.add('host')
    tenant=t.add('guest')
    tomorrow=datetime.now(timezone(timedelta(hours=8)))+timedelta(days=1)
    def local(hour,minute=0):
        return tomorrow.replace(hour=hour,minute=minute,second=0,microsecond=0).isoformat()
    def build(community,unit,first=False):
        address='文新街道'+community+' 3 幢 201 室'
        housing=grant_owner(t,'host',address) if first else None
        return Home(t,'host',unit,community,community+' · '+unit,housing,address,318000)
    homes=[build('晴川里','东庭一居',True),build('栖湖公寓','南向两居'),build('松月庭','沿河一居'),
           build('枫桥里','露台两居'),build('花溪坊','朝南一居')]
    def accept(n,start):
        return accepted(t,'host','guest',homes[n].units[0],start)
    early=accept(0,local(10))
    later=pay(t,'guest',accept(1,local(16,30)))
    def visit(n):
        return arrive(t,'host','guest',pay(t,'guest',accept(n,instant(hours=n+4))))
    online=contract(t,'host','guest',visit(3),318000)
    v=visit(4)
    offline=t.post('bookings/%s/intent'%v['id'],'host',action(v))
    confirmed=t.post('intents/%s/confirm'%offline['id'],'host',dict(version=offline['version'],
            signed=True,firstRentPaid=True,evidenceFileIds=[t.jpeg('host','LEASE_EVIDENCE')]))
    assert confirmed['ownerConfirmed'] and not confirmed['tenantConfirmed']
    notice=wait_for(lambda:t.sql('message',"""SELECT notice_id FROM business_notice_entry
        WHERE user_id=%s AND booking_id=%s AND subject_type='BOOKING' ORDER BY notice_id DESC LIMIT 1""",
        tenant,early['id']))[0][0]
    t.report.update(accepted=early['id'],paid=later['id'],contract=online['id'],offline=offline['id'],notice=notice)
    fixture=dict(accepted=dict(id=early['id']),paid=dict(id=later['id']),vacant=dict(propertyId=homes[2].id,
        unitId=homes[2].units[0],name='沿河一居'),contract=dict(id=online['id'],intentId=online['intentId']),
        offline=dict(id=offline['id']),visitDay=tomorrow.date().isoformat(),notice=notice)
    t.browser('orders-live',(24200,),dict(ORDERS_FIXTURE=json.dumps(fixture,ensure_ascii=False),
        ORDERS_USERNAME=t.names['guest'],ORDERS_PASSWORD=t.secret,ORDERS_OWNER=t.names['host']))
    entries=t.read('SELECT kind,amount_fen FROM deposit_transaction WHERE booking_id=%s ORDER BY id',early['id'])
    assert entries==(('PAY',5000),('REFUND',5000))
    lease=t.call('contracts/%s'%online['id'],'guest')
    assert lease['status']=='ACTIVE'
    invoices=[(b['status'],b['paidFen'],b['creditFen']) for b in lease['bills'][:2]]
    assert invoices==[('PAID',313000,5000),('PAID',318000,0)]
    assert t.value("SELECT COUNT(*) FROM lease_intent WHERE id=%s AND status='REVIEW'",offline['id'])==1
    assert t.value('SELECT COUNT(*) FROM booking WHERE unit_id=%s AND tenant_user_id=%s',homes[2].units[0],tenant)==1
    assert t.reconcile()
    net=json.loads((t.proof/'network.json').read_text('utf8'))
    assert not [r for r in net['records'] if r['status']>=400]
    t.report.update(invoices=invoices,deposits=entries,review='REVIEW',responses=len(net['records']))
    assert len(t.report['browser']['captures'])==11
    for h in homes:h.publication(False)
if __name__=='__main__':run('orders',test)
