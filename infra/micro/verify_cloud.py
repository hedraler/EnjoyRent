"""Explicit cloud exercise. Review builds a synthetic plan without calling the model."""
from __future__ import annotations
import os,sys,ast,json,uuid,asyncio,time,logging,traceback
from contextlib import asynccontextmanager,contextmanager
from pathlib import Path
import httpx
import lab,runner

sys.path.insert(0,str(lab.AGENT))
from backend import cloud
from backend.retrieval.job import Snapshot,configured
from backend.retrieval.platform import search_terms
from backend.contracts import InventoryFilters
from backend.retrieval.documents import sha
from backend.retrieval.standalone import chunks

OUT=lab.ROOT.parent/'EnjoyRent微服务改造/证据'
BASE='/api/agent/v1'
CASES={
    'dev':[('desk-room','杭州分间，想要书桌','ROOM',None,'match',{5,9}),
           ('living-room','杭州整租，想看有客厅的房源，按月租从低到高排','WHOLE',None,'rent',{2})],
    'test':[('metro','杭州整租，想看地铁附近的房子','WHOLE',None,'match',{10}),
            ('desk-whole','杭州整租，月租不超过4200元，想要书桌，按月租从低到高排','WHOLE',4200,'rent',{3})]
}

def activate(env):
    if env not in lab.ENVS:raise ValueError("invalid environment")
    runner.check()
    for key in ('DASHSCOPE_API_KEY','PYTEST_CURRENT_TEST','RENT_MODEL_SECRET','AMAP_WEB_SERVICE_KEY'):
        os.environ.pop(key,None)
    os.environ.update(runner.info(env,'agent')[2])
    os.environ.pop("RENT_MODEL_SECRET", None)
    os.environ.pop("RENT_INDEX_DOCUMENTS", None)
    os.environ["RENT_REPLAY_CAPTURE"] = str(lab.LOCAL/env/"agent/replay")

@asynccontextmanager
async def authenticated(env,roles=('tenant','admin')):
    async with httpx.AsyncClient(base_url=runner.url(env,'gateway'),trust_env=False,follow_redirects=False,timeout=42) as client:
        accounts={}
        try:
            for role in roles:
                assert role in ('tenant','admin','owner','creator')
                r=await client.post('/api/auth/login',json=dict(username='demo_'+role,password=lab.config()['DEMO_PASSWORD']))
                r.raise_for_status()
                accounts[role]=r.json()['data']
            yield client,{k:v['accessToken'] for k,v in accounts.items()}
        finally:
            for v in accounts.values():
                r=await client.post('/api/auth/logout',json=dict(refreshToken=v['refreshToken']))
                r.raise_for_status()

def auth(t):return {'Authorization':'Bearer '+t}

def approved_fixture(items):
    tree=ast.parse((lab.SCRIPTS/'database/demo.py').read_text('utf8'))
    homes=ast.literal_eval(next(n.value for n in tree.body if isinstance(n,ast.Assign)
                          and getattr(n.targets[0],'id',None)=='HOMES'))
    approved=[]
    for city,district,estate,title,desc,_,rooms in homes:
        for name,meters,rent,facing in rooms:
            approved.append(dict(city=city,district=district,title=estate+' · '+title,unitName=name,community=estate,
                    description=desc,area=meters,monthlyRentFen=rent*100,facing=facing,bath=len(rooms)==1,
                    rentalMode='WHOLE' if len(rooms)==1 else 'ROOM'))
    approved.append(dict(city='杭州市',district='西湖区',title='湖畔地铁阳光两居',unitName='整套两居',community='演示小区',
            description='合成验收样本，独立阳台，地铁步行十分钟。',area=82,monthlyRentFen=301000,
            facing=None,bath=None,rentalMode='WHOLE'))
    if [r['unitId'] for r in items]!=list(range(1,len(approved)+1)):raise ValueError("unexpected public set")
    for item,fixture in zip(items,approved,strict=True):
        u=item.get('unit')
        if not u:raise ValueError("incomplete public sample")
        different=[k for k,v in fixture.items() if u.get(k)!=v]
        if different:raise ValueError('fixture '+str(item['unitId'])+' mismatched '+','.join(different))

def inputs_for(env,docs,projection):
    known=projection.cached(docs)
    fresh=[d.text for d in docs if projection.vector_key(d) not in known]
    inputs=[]
    def allow(kind,obj):
        inputs.append(dict(kind=kind,sha256=cloud.fingerprint([kind,obj])))
    for batch in chunks(fresh,10):
        allow('embed_document',cloud.embedding_payload(batch))
    tests=[]
    for name,text,mode,cap,order,relevant in CASES[env]:
        f=InventoryFilters(mode=mode,budget=cap,order=order,city='杭州')
        phrase=search_terms(text,f)
        assert phrase in ('整租 地铁','整租 书桌','分间 书桌','整租 客厅')
        eligible=[d for d in docs if d.original["city"].removesuffix('市')=='杭州' and d.original["rentalMode"]==mode
                  and (not cap or d.original['monthlyRentFen']<=100*cap)]
        assert len(eligible)>=2
        allow('embed_query',cloud.embedding_payload([phrase]))
        if order != 'rent':
            allow('rerank',cloud.rerank_payload(phrase,[d.text for d in sorted(eligible,key=lambda d:int(d.uid))]))
        tests.append(dict(name=name,mode=mode,order=order,cap=cap,
                          expected=[d.uid for d in eligible],reference=sorted(relevant)))
    assert len({r['sha256'] for r in inputs})==len(inputs)
    return dict(environment=env,version='A3.1',models=['text-embedding-v4','qwen3-rerank'],
        region='cn-beijing',docs=[dict(id=d.uid,key=d.key,textSha256=sha(d.text)) for d in docs],
        cases=tests,inputs=inputs)

@contextmanager
def permission(plan,digest):
    if not digest or cloud.fingerprint(plan)!=digest:raise ValueError('review required')
    env=plan['environment']
    for service in ('gateway','user','property','trade','search','agent'):
        if not runner.owned(runner.path(env,service)) or not runner.ready(env,service):
            raise RuntimeError('service unavailable '+service)
    # The review authorizes only this explicit inventory exercise. Normal queries never start it.
    path=runner.info(env,'agent')[2].get('RENT_MODEL_SECRET')
    if not path or not Path(path).is_file():
        raise RuntimeError("Missing cloud configuration")
    # Only the isolated Milvus exercise may retain numeric replay responses.
    folder=Path(os.environ["RENT_REPLAY_CAPTURE"])
    folder.mkdir(parents=True,exist_ok=True)
    permit=folder/"capture.allow"
    keys=[item["sha256"] for item in plan["inputs"] if item["kind"] in {"embed_query","rerank"}]
    with permit.open("x",encoding="ascii") as stream:
        stream.write("\n".join(keys)+"\n")
    os.environ.update(RENT_MODEL_SECRET=path, RENT_INDEX_DOCUMENTS="1")
    try:
        yield
    finally:
        os.environ.pop("RENT_MODEL_SECRET",None)
        os.environ.pop("RENT_INDEX_DOCUMENTS",None)
        permit.unlink(missing_ok=True)


async def probe(client,token,text,view=None):
    if view is None:
        response=await client.post(BASE+'/sessions',headers=auth(token),json={})
        response.raise_for_status()
        view=response.json()
    begin=time.perf_counter()
    events=[]
    frames=[]
    def ms():return round((time.perf_counter()-begin)*1000,2)
    async with client.stream('POST',BASE+'/sessions/'+view['sessionId']+'/runs',headers=auth(token),
         json=dict(text=text,version=view['version'],clientMessageId=str(uuid.uuid4()))) as r:
        r.raise_for_status()
        request=r.headers['x-request-id']
        assert 'text/event-stream' in r.headers.get('content-type','')
        async for line in r.aiter_lines():
            if not line.startswith('data: '):continue
            event=json.loads(line[6:])
            assert event['seq']==len(frames)+1
            events.append(event)
            frames.append(dict(type=event['type'],at=ms()))
    if not events or events[-1]['type']!='completed':raise RuntimeError("SSE search failed")
    view=events[-1]['view']
    last=view['lastRun']
    assert all(x['runId']==last['runId'] for x in events)
    trace=last['retrieval']
    assert trace['requestId']==request
    first=next(x['at'] for x in frames if x['type']=='answer_delta')
    summary=dict(requestId=request,runId=last['runId'],status=last['status'],retrieval=trace,
        shown=[dict(unitId=u['unitId'],revision=u['revision'],rent=u['monthlyRentFen']) for u in view['units'][:3]],
        evidence=last['evidence'],issues=last['degraded'],firstAnswerMs=first,totalMs=ms(),frames=frames,
        usage=last['usage'],steps=last['steps'],restrictedNotice=any(k in ''.join(e['text'] for e in events
            if e['type']=='answer_delta') for k in ('未完成','暂不可用','仅依据','未启用')))
    return view,summary

def validate(test,summary,view,docs,real):
    trace=summary['retrieval']
    expected=set(test['expected'])
    actual=trace['fusedIds']
    assert set(actual)==expected and len(actual)==len(expected)
    assert trace['keywordIds'] and trace['keywordMatches']>=1 and trace['esReturned']==len(expected)
    assert view['filters']['mode']==test['mode'] and view['filters']['city']=='杭州'
    assert view['filters']['budget']==test['cap'] and view['filters']['order']==test['order']
    assert summary['evidence']['pricesMatch'] and len(summary['shown'])==3
    fresh={d.uid:d.original for d in docs}
    for u in view['units']:
        assert u['unitId'] in expected
        assert all(fresh[u['unitId']][k]==u[k] for k in ('revision','propertyId','monthlyRentFen'))
    if test['order']=='rent':
        rents=[u['monthlyRentFen'] for u in view['units']]
        assert rents==sorted(rents)
    if real:
        assert summary['status']=='completed' and not summary['issues']
        assert set(trace['vectorIds'])==expected
        assert trace['reranker']==('price_order' if test['order']=='rent' else 'cloud/qwen3-rerank')
        assert summary['usage']['calls']==(1 if test['order']=='rent' else 2)
    else:
        assert summary['status']=='partial' and summary['restrictedNotice'] and summary['usage']['calls']==0
    summary.update(hardViolations=0,staleShown=0,reference=test['reference'],
        relevantAt3=len({int(u['unitId']) for u in summary['shown']}&set(test['reference'])))

async def verify(env,action,digest=None):
    activate(env)
    projection=configured()
    async with authenticated(env) as (client,tokens):
        response=await client.get('/api/rent-assistant/public-index?after=0',headers=auth(tokens['tenant']))
        assert response.status_code==403
        source=Snapshot(client,tokens['admin'])
        snapshot=await source(0)
        assert snapshot.get('next') is None
        approved_fixture(snapshot['items'])
        docs=list(map(projection.decode,snapshot['items']))
        plan=inputs_for(env,docs,projection)
        report=dict(plan=plan,digest=cloud.fingerprint(plan),tenant=403,admin=200,queries=[])
        health=await client.get(BASE+'/health')
        h=health.json()
        assert h['mode']=='enjoyrent' and h['index']['environment']==env
        assert h['index']['engine']=='milvus-standalone' and h['vectors']=='cloud' and h['parser']=='local' and not h['langfuse']
        report['health']=h
        if action=='review':
            report['snapshots']=source.requests
            lab.write_json(OUT/f'05/review-{env}.json',report)
            print('REVIEW',env,report['digest'],'inputs',len(plan['inputs']))
            return
        if action!='execute':raise ValueError('unknown action')
        review=json.loads((OUT/f'05/review-{env}.json').read_text('utf8'))
        assert review['digest']==digest and review['plan']==plan
        run_ids=[]
        report['runIds']=run_ids
        report['snapshots']=source.requests
        def persist():
            report['indexUsage']=usage.summary()
            lab.write_json(OUT/f'05/cloud-{env}.json',report)
        with permission(plan,digest),cloud.collect_usage() as usage:
            run_ids.append(usage.run_id)
            try:
                report['index']=await projection.sync(source,cloud)
                assert report['index']['total']==len(docs)
                print('INDEX',env,report['index'],usage.summary(),flush=True)
                persist()
                for case,test in zip(CASES[env],plan['cases'],strict=True):
                    view,row=await probe(client,tokens['tenant'],case[1])
                    run_ids.append(row['runId'])
                    report['queries'].append(row)
                    print('QUERY',test['name'],row['status'],row['issues'],row['usage'],flush=True)
                    persist()
                    validate(test,row,view,docs,True)
                    if 'repeat' not in report:
                        report['repeat']=await projection.sync(source,cloud)
                        assert report['repeat']['embedded']==report['repeat']['updated']==0
                report['ready']=(await client.get(BASE+'/health')).json()['index']
                assert report['ready']['ready']
            finally:persist()
        assert sum(q["usage"]["calls"] for q in report["queries"]) + usage.summary()["calls"] == len(plan["inputs"])
        report['passed']=True
        persist()
        print('PASS',env,'queries',len(report['queries']),flush=True)

if __name__=='__main__':
    logging.disable(logging.CRITICAL)
    if not __debug__:raise SystemExit("Safety assertions must be enabled")
    try:asyncio.run(verify(*sys.argv[1:]))
    except Exception as exc:
        print("FAILED", type(exc).__name__,
            [(Path(x.filename).name,x.lineno) for x in traceback.extract_tb(exc.__traceback__)][-8:],
            str(exc)[:90] if isinstance(exc,cloud.CloudError) or str(exc).startswith("fixture ") else "")
        sys.exit(1)
