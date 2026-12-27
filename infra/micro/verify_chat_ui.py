"""ScopedChatScenario through gateway, six concurrent live sockets plus reconnect and rejection."""
import json
import lab
from browser_lab import run
from scenario_data import grant_owner, grant_creator, Home, normal, offer
from trade_test import wait_for

def test(t):
    def add(k):return dict(id=t.add(k),username=t.names[k])
    a,b,visitor=[add(k) for k in ['one','two','visitor']]
    x,y=a['id'],b['id']
    assert x<y
    for role in ['one','two']:grant_creator(t,role)
    first=Home(t,'two','向南一居','松园',housing=grant_owner(t,'two'))
    second=Home(t,'two','朝东两居','青园')
    reverse=Home(t,'one','向西一居','宁园',housing=grant_owner(t,'one'))
    def ref(h):return dict(propertyId=h.id,unitId=h.units[0],name=h.data['units'][0]['name'],community=h.data['community'])
    co=t.post('cooperations','one',offer(first.units[0],100,100))
    post=normal(t,'two','周末看房记录')
    def card(uid,creator):
        return t.sql('message','SELECT creator_role,owner_role FROM member_card WHERE id=%s',uid)==((creator,1),)
    wait_for(lambda:card(x,1) and card(y,1))
    with lab.connect('ms_test_message') as db,db.cursor() as c:
        c.execute("""INSERT INTO conversation(user_low,low_scope,user_high,high_scope)
              VALUES(%s,'PERSONAL',%s,'OWNER')""",(x,y))
        canonical=c.lastrowid
        c.execute('INSERT INTO conversation(user_low,user_high,legacy_only,merged_into_id) VALUES(%s,%s,TRUE,%s)',(x,y,canonical))
        alias=c.lastrowid
        db.commit()
    fixture=dict(a=a,b=b,visitor=visitor,first=ref(first),second=ref(second),reverse=ref(reverse),
                 cooperation=co['id'],post=post['id'],alias=alias,canonical=canonical)
    t.report.update(alias=alias,canonical=canonical,post=post['id'],cooperation=co['id'])
    t.browser('scoped-chat-live',(24200,),dict(CHAT_FIXTURE=json.dumps(fixture,ensure_ascii=False),CHAT_PASSWORD=t.secret))
    q=lambda sql,*args:t.sql('message',sql,*args)[0][0]
    assert q('SELECT COUNT(*) FROM conversation WHERE user_low=%s AND user_high=%s AND legacy_only=0',x,y)==3
    assert q("""SELECT COUNT(*) FROM post_share_recipient r JOIN post_share_request q ON q.id=r.request_id
             WHERE q.sender_user_id=%s""",x)==2
    assert q("""SELECT COUNT(*) FROM consultation_message m JOIN conversation c ON c.id=m.conversation_id
            WHERE c.user_low=%s AND c.user_high=%s AND (m.context_type IS NOT NULL OR m.context_id IS NOT NULL)""",x,y)==0
    # Simulate the legacy role removal only on the newly created test author. Trigger the normal versioned event.
    assert y==t.report['users']['two']
    assert t.sql('user',"DELETE FROM user_role WHERE user_id=%s AND role='CREATOR'",y,write=True)==1
    assert set(t.call('me','two')['roles'])=={'TENANT','OWNER'}
    t.call('profile','two',dict(displayName='松园样本房东',bio=''),'PUT')
    wait_for(lambda:card(y,0))
    detail=t.client.request('alias-owner','/api/conversations/'+str(alias),200,
                  t.people['one']['accessToken'],headers={'X-Chat-Workspace':'TENANT'}).json()['data']
    other=detail['other']
    assert detail['id']==canonical and other['chatScope']=='OWNER' and other['hasOwnerRole'] and not other['hasCreatorRole']
    proto=json.loads((t.proof/'protocol.json').read_text('utf8'))
    net=json.loads((t.proof/'network.json').read_text('utf8'))
    assert all(r['expected']==r['status'] for r in proto['requests'])
    assert proto['sockets']==8
    assert [r['status'] for r in net['records'] if r['status']>=400]==[404]
    t.report.update(conversations=3,targets=2,legacyRequestAccepted=True,creatorRevoked=True,
                    contextLeaks=0,http=len(proto['requests']),sockets=proto['sockets'],browserResponses=len(net['records']))
    for home in [first,second,reverse]:home.publication(False)

if __name__=='__main__':run('scoped-chat',test)
