"""Verify authenticated SSE, card order, account and booking boundaries against the local services."""
import json,uuid,sys,lab,runner,time,re,hashlib
from datetime import datetime,timezone,timedelta
from concurrent.futures import ThreadPoolExecutor
from trade_test import TestLab
from verify_social import wait_for
from verify_identity import Client
P='/api/agent/v1'

def exercise(env):
    readiness=Client(env).request("health",P+"/health").json()
    if readiness["vectors"]!="offline":
        raise RuntimeError("Run the booking drill against an offline Agent")
    t=TestLab(env)
    paths=[]
    def call(name,route,who='tenant',body=None,expected=200,method=None):
        p=t.people[who]
        r=t.client.request(name,P+route,None,p['accessToken'],body,method=method)
        if r.status_code not in ([expected] if isinstance(expected,int) else expected):
            raise AssertionError((name,r.status_code))
        paths.append(dict(name=name,id=r.headers.get('X-Request-Id'),runId=r.headers.get('X-Run-Id'),status=r.status_code))
        if r.status_code>=400:return r.status_code
        if 'text/event-stream' in r.headers.get('content-type',''):
            return [json.loads(line[6:]) for line in r.content.decode('utf8').splitlines() if line.startswith('data: ')]
        return r.json()
    def facts():
        views=[]
        for table in ['user_property_view','user_post_view']:
            for n in range(4):
                views.extend(t.sql('promotion',f'SELECT * FROM {table}_0{n} WHERE user_id=%s',t.user('tenant')))
        touches=t.sql('promotion','SELECT * FROM promotion_touch WHERE tenant_user_id=%s ORDER BY id',t.user('tenant'))
        return dict(views=len(views),touches=len(touches),digest=hashlib.sha256(repr((sorted(views),touches)).encode()).hexdigest())
    visit=facts()
    v=call('create','/sessions',body={})
    sid=v['sessionId']
    path='/sessions/'+sid
    def turn(text,refs=None,label='ask',idem=None):
        nonlocal v
        sent=dict(text=text,version=v['version'],listVersion=v['listVersion'],
                  clientMessageId=idem or str(uuid.uuid4()),cardRefs=refs or [])
        frames=call(label,path+'/runs',body=sent)
        assert [x['seq'] for x in frames]==list(range(1,len(frames)+1))
        assert frames[-1]['type']=='completed',(label,[x['type'] for x in frames])
        v=frames[-1]['view']
        assert all(x['runId']==frames[0]['runId'] for x in frames)
        paths[-1].update(runId=frames[0]['runId'],events=[x['type'] for x in frames])
        return v['messages'][-1]
    initial=turn('杭州整租，月租不超过4200元，想要书桌，按月租从低到高排',label='search')
    first=initial['unitIds']
    assert len(first)==3
    assert v['lastRun']['status']=='partial' and v['lastRun']['usage']['calls']==0
    assert v['lastRun']['retrieval']['keywordIds'] and 'query_embedding' in v['lastRun']['degraded']
    refs=[dict(unitId=u,messageId=initial['id']) for u in first]
    compare=turn('对比这两套房源',refs[:2],label='compare')
    assert compare['comparisonIds']==first[:2]
    more=turn('换一批',label='seen')
    assert more['unitIds'] and not set(more['unitIds'])&set(first)
    assert not v['lastRun']['usage']['calls']
    old=call('historicalCard',path+'/check',body=refs[0])
    assert old['unitId']==first[0]
    assert any(x.get('unitIds')==first for x in v['messages'])
    call('otherHistory',path,'creator',expected=404)
    call('otherCard',path+'/check','creator',refs[0],404)
    history=call('history','/sessions?q=杭州')
    assert sid in str(history)
    second=t.client.login()
    t.people['device']=second
    seen=call('otherDevice',path,'device')
    assert seen['messages']==v['messages']
    choose=turn('预约看房',[refs[0]],label='openBooking')
    window=call('slot',path+'/slots/'+first[0]+'?messageId='+choose['id'])
    assert window['feeFen']==5000 and window['simulated'] is False
    slot=(datetime.now(timezone(timedelta(hours=8)))+timedelta(days=2)).replace(hour=14,minute=10,second=0,microsecond=0).isoformat()
    preview=dict(messageId=choose['id'],unitId=first[0],slot=slot,version=v['version'])
    v=call('preview',path+'/drafts',body=preview)
    draft=v['draft']
    assert draft['feeFen']==5000 and not draft['simulated'] and draft['confirmationToken'] not in json.dumps(v['messages'])
    submit='/booking-drafts/'+draft['draftId']+'/confirm'
    check='/booking-operations/'+draft['operationId']
    request=draft['requestId']
    decision={k:draft[k] for k in ('confirmationToken','draftVersion')}
    def copies():return t.value('SELECT COUNT(*) FROM booking WHERE tenant_user_id=%s AND request_id=%s',t.user('tenant'),request)
    assert copies()==0 and call('waiting',check)['status']=='WAITING'
    call('otherConfirm',submit,'creator',decision,404)
    call('otherOperation',check,'creator',expected=404)
    call('forged',submit,body=dict(decision,confirmationToken='x'*40),expected=409)
    call('stale',submit,body=dict(decision,draftVersion=draft['draftVersion']+1),expected=409)
    assert copies()==0
    # Restart before submitting: this confirmation belongs to the authenticated account on both devices.
    runner.stop(runner.path(env,'agent'))
    assert t.call('posts?size=3',None)['items']
    runner.start(env,'agent')
    assert call('recoverPreview',path,'device')['draft']['requestId']==request
    with ThreadPoolExecutor(max_workers=3) as pool:
        results=list(pool.map(lambda role:call('concurrentConfirm',submit,role,decision,(200,202)),('tenant','device','tenant')))
    result=call('recoverByOperation',check,'device')
    assert result['status']=='COMPLETED' and result['booking']['requestId']==request
    booking=result['booking']
    assert booking['status']=='REQUESTED' and copies()==1 and not booking['simulated']
    bid=int(booking['id'])
    assert t.value('SELECT COUNT(*) FROM deposit_transaction WHERE booking_id=%s',bid)==0
    lookup=path+'/bookings/'+request
    assert call('lookup',lookup)['id']==str(bid)
    call('crossLookup',lookup,'creator',expected=404)
    replay=call('retryOriginal',submit,'tenant',decision)
    assert replay['booking']['id']==str(bid)
    assert len([m for m in replay['messages'] if m.get('receipt')])==1
    order=t.call('bookings/'+str(bid))
    assert order['status']=='REQUESTED'
    assert t.cancel(order)['status']=='CANCELLED'
    assert call('currentStatus',lookup,'device')['status']=='CANCELLED'
    v=call('recover',path)
    last=turn('我的预约',label='latest')
    assert last['receipt']['status']=='CANCELLED' and copies()==1
    assert visit==facts()
    t.client.logout(second['refreshToken'])
    call('revoked',path,'device',expected=401)
    logs=(lab.LOCAL/env/'logs/agent.log').read_text('utf8',errors='replace')
    gate=(lab.LOCAL/env/'logs/gateway.log').read_text('utf8',errors='replace')
    for item in paths:
        parent=item['id']
        if item['name']=='revoked':continue
        entry=re.search('request='+parent+r' agentMs=([0-9.]+) status=\d+ callbacks=(\d+) meCalls=(\d+)',logs)
        assert entry and entry[3]=='0',item['name']
        item.update(agentMs=float(entry[1]),callbacks=int(entry[2]),meCalls=0)
        children=re.findall('request='+parent+r' child=([\da-f-]{36}) callback=(\w+) ms=([0-9.]+) status=(\d+)',logs)
        item['children']=[dict(id=a,kind=b,ms=float(c),status=int(d)) for a,b,c,d in children]
        assert item['callbacks']==len(children)
        for node in [item,*item['children']]:
            timings=re.search('request='+node['id']+r' upstream=\w+ status=.*? sessionCalls=(\d+) authUs=(\d+) forwardUs=(\d+) totalUs=(\d+)',gate)
            assert timings and int(timings[1])==1,(node['id'],item['name'])
            node.update(verifyCalls=1,authUs=int(timings[2]),forwardUs=int(timings[3]),totalUs=int(timings[4]))
    for u in ['tenant','creator','owner','admin']:t.client.logout(t.people[u]['refreshToken'])
    out=lab.ROOT.parent/'EnjoyRent微服务改造/证据/05'
    lab.write_json(out/f'booking-{env}.json',dict(booking=bid,orderRequest=request,original=first,next=more['unitIds'],
        crossAccountBlocked=True,businessRows=1,walletEntries=0,activityBeforeAndAfter=visit,
        steps=paths,platformOnly=True,vectors='offline',final='CANCELLED'))
    print('PASS booking',bid,'original',first,'next',more['unitIds'],'requests',len(paths))
if __name__=='__main__':exercise(sys.argv[1])
