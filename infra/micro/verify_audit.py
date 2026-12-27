"""Validate audit aggregation, permission checks, monotonic inventory confirmations."""
from trade_test import *
from verify_wallet import internal
import sys

def verify(env):
    t=TestLab(env)
    private='admin/operation-events'
    t.call(private,status=403)
    t.call(private+'?size=51','admin',status=400)
    internal(t.client,'property','/internal/admin/events',dict(id=0,size=2),403)
    expected=[]
    for name in lab.SERVICES:
        for eid,at in t.sql(name,'SELECT id,created_at FROM operation_event'):
            expected.append((at,eid,name))
    expected.sort(reverse=True)
    actual=[]
    for n in range(1,2+(len(expected)-1)//50):
        page=t.call(private+'?page='+str(n)+'&size=50','admin')
        assert page['total']==len(expected)
        actual.extend((row['id'],row['service']) for row in page['items'])
    assert len(actual)==len(set(actual))
    assert actual==[(num,name) for at,num,name in expected]
    assert t.call(private+'?page=9999&size=1','admin')['items']==[]
    v=t.sql('property','SELECT version FROM rental_property WHERE id=1')[0][0]
    op='SEQ_'+key()
    q=dict(operation=op,unit=1,actor=t.user('tenant'),purpose='BOOK',version=v)
    def request(name,body,status=200):
        return internal(t.client,'property','/internal/inventory/'+name,body,status)
    assert request('hold',q).json()['phase']=='HELD'
    def confirm(sequence,commit=True,until=None,status=200):
        return request('finish',dict(operation=op,sequence=sequence,commit=commit,until=until),status)
    until=instant(hours=3)
    assert confirm(2,until=until).json()['phase']=='ACTIVE'
    confirm(2,until=until)
    confirm(2,until=instant(hours=1),status=409)
    assert confirm(1,False).json()['phase']=='ACTIVE'
    assert t.sql('property',"SELECT expires_at IS NOT NULL FROM unit_decision WHERE operation_id=%s",op)==((1,),)
    assert confirm(3,False).json()['phase']=='RELEASED'
    assert confirm(2,True).json()['phase']=='RELEASED'
    assert confirm(4,True).json()['phase']=='RELEASED'
    t.store('audit',services=list(lab.SERVICES),records=len(actual),unique=True,order=True,
        sequence=[2,2,'2 conflict',1,3,2,4],final='RELEASED')
    print('PASS',env,'audit',len(actual),'unique records and ordered confirmations')
if __name__=='__main__':verify(sys.argv[1])
