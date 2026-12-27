"""Success, history, idempotency, real property service outage and recovery."""
import runner
from browser_lab import run
from scenario_data import Home, grant_creator, grant_owner, offer, promote, normal, accepted, pay, arrive, contract
from trade_test import action, instant, wait_for

def check(t):
    for role in ('host','writer','renter'):t.add(role)
    housing=grant_owner(t,'host')
    grant_creator(t,'writer')
    t.call('profile','writer',dict(displayName='林予安',bio=''),'PUT')
    h=Home(t,'host',['东向次卧','朝南主卧','河景次卧'],housing=housing)
    one,two,three=h.units
    ordinary=normal(t,'writer','周末步行，记下小区附近的三家菜店')
    removed=promote(t,'writer','host',three,'傍晚看房记：沿河一侧的采光')
    terms=offer(two)
    rented=promote(t,'writer','host',two,'文溪里看房手记：朝南主卧的午后',terms=terms)
    available=promote(t,'writer','host',one,'沿着地铁去看房：文溪里的东向次卧')
    t.post('posts/%s/hide'%removed['id'],'writer',action(removed))
    h.edit(units=h.data['units'][:2])
    h.publication(True,review=True)
    assert h.units[:2]==[x['id'] for x in h.saved['units']]
    b=accepted(t,'host','renter',two,instant(hours=27))
    paid=pay(t,'renter',b)
    arrived=arrive(t,'host','renter',paid)
    signed=contract(t,'host','renter',arrived,payable=295000)
    t.report.update(booking=b['id'],contract=signed['id'],intent=signed['intentId'],
                    posts=[x['id'] for x in [available,rented,removed,ordinary]])
    wait_for(lambda:not t.select(two))
    path='creator/content?status=all&kind={}&days=0&keyword=&page={}&size={}'
    token=t.people['writer']['accessToken']
    def page(kind='promotion',n=1,size=8):
        data=t.call(path.format(kind,n,size),'writer')
        assert housing['propertyLocation'] not in str(data)
        return data
    def item(row,post,reason=None):
        assert row['post']['id']==post['id']
        prop=row['property']
        assert prop['available'] is (reason is None) and prop['unavailableReason']==reason
        if reason in ('NOT_LISTED','UNIT_MISSING'):
            assert prop['propertyId'] is None and not prop.get('photoFileId')
            assert not row['post'].get('community') and not row['post']['cardActive']
    def rejected(unit,message):
        res=t.client.request('offer-conflict','/api/cooperations',409,token,offer(unit))
        assert res.json()['message']==message
    data=page()
    rows=data['posts']['items']
    assert data['counts']['all']==data['posts']['total']==len(rows)==3
    item(rows[0],available)
    assert rows[0]['post']['cardActive']
    item(rows[1],rented,'RENTED')
    item(rows[2],removed,'UNIT_MISSING')
    assert rows[1]['authorizationStatus']=='ACTIVE' and not rows[1]['post']['cardActive']
    assert rows[2]['post']['status']=='HIDDEN'
    all_posts=page('all')['posts']
    assert all_posts['total']==len(all_posts['items'])==4
    plain=all_posts['items'][-1]
    assert plain['post']['id']==ordinary['id'] and plain['property'] is None
    last=page('promotion',2,2)['posts']
    assert last['total']==3 and len(last['items'])==1
    item(last['items'][0],removed,'UNIT_MISSING')
    msg='房源未上架、正在复核或出租对象已移除'
    rejected(two,'该出租对象已经出租')
    rejected(three,msg)
    assert t.post('cooperations','writer',terms)['id']==rented['cooperationId']
    t.post('cooperations','writer',dict(terms,arrivalFen=3000),409)
    t.report['mixed']=['AVAILABLE','RENTED','UNIT_MISSING','NORMAL']
    t.browser('creator-content-availability-live',(24200,),dict(CREATOR_IT_USER=t.names['writer'],CREATOR_IT_PASS=t.secret))
    runner.check()
    try:
        runner.stop(runner.path('test','property'))
        r=t.client.request('unavailable','/api/'+path.format('promotion',1,8),503,token)
        assert r.json()['code']==50301
        assert t.post('cooperations','writer',terms)['id']==rented['cooperationId']
        assert page('normal')['posts']['total']==1
    finally:
        runner.start('test','property')
    item(page()['posts']['items'][1],rented,'RENTED')
    h.publication(False)
    item(page()['posts']['items'][0],available,'NOT_LISTED')
    rejected(one,msg)
    h.edit(description='本轮调整室内说明，等待新的版本审核。')
    pending=t.post(h.path+'/submit','host',dict(version=h.saved['version']))
    assert pending['status']=='PENDING'
    item(page()['posts']['items'][1],rented,'NOT_LISTED')
    intent=signed['intentId']
    version=t.value('SELECT version FROM lease_intent WHERE id=%s AND booking_id=%s',intent,b['id'])
    ended=t.post('admin/intents/%s/end'%intent,'admin',dict(version=version,reason='本次签约演练双方同意结束'))
    assert ended['status']=='ENDED'
    wait_for(lambda:t.sql('property',"SELECT COUNT(*) FROM unit_decision WHERE unit_id=%s AND purpose='LEASE' AND phase<>'RELEASED'",two)==((0,),),18)
    review=dict(version=pending['version'],approve=False,reason='本次测试暂不上架，变更房间后再审')
    t.post('admin/properties/%s/review'%h.id,'admin',review,409)
    t.post('admin/properties/%s/review'%h.id,'admin',dict(review,version=h.current()['version']))
    t.report['staleReviewRejected']=True
    active=t.sql('property',"""SELECT operation_id,expires_at FROM unit_decision
          WHERE property_id=%s AND unit_id=%s AND purpose='BOOK' AND phase='ACTIVE'""",h.id,two)
    assert len(active)==1
    at=t.value("SELECT arrived_at FROM booking WHERE id=%s AND status='ARRIVED' AND tenant_user_id=%s",b['id'],t.user('renter'))
    assert (active[0][1]-at).total_seconds()==7*86400
    change=dict(version=h.current()['version'],content=dict(h.data,units=h.data['units'][1:]))
    t.call(h.path,'host',change,'PUT',409)
    # Advance only the two clocks of this isolated visit, keeping their seven-day gap intact.
    assert t.alter("""UPDATE booking SET arrived_at=arrived_at-INTERVAL 8 DAY,starts_at=starts_at-INTERVAL 8 DAY
          WHERE id=%s AND tenant_user_id=%s AND arrived_at=%s""",b['id'],t.user('renter'),at)==1
    assert t.sql('property',"""UPDATE unit_decision SET expires_at=expires_at-INTERVAL 8 DAY
        WHERE operation_id=%s AND property_id=%s AND purpose='BOOK' AND expires_at=%s""",
        active[0][0],h.id,active[0][1],write=True)==1
    t.report['structureProtection']=dict(days=7,whileActive=409,simulatedAdvanceDays=8)
    h.edit(units=h.data['units'][1:])
    h.publication(True,review=True)
    item(page()['posts']['items'][0],available,'UNIT_MISSING')
    h.publication(False)
    assert t.sql('promotion','SELECT COUNT(*) FROM cooperation WHERE creator_user_id=%s',t.user('writer'))==((3,),)
    payment=t.read('SELECT amount_fen,credit_fen,paid_fen FROM rent_payment WHERE bill_id=%s',signed['bills'][0]['id'])
    assert payment==((300000,5000,295000),)
    assert t.reconcile()
    t.report.update(failureCode=50301,recovery=True,lease='ENDED',payment=payment,unlisted=True,unavailableReplay=True)
if __name__=='__main__':run('creator-content',check)
