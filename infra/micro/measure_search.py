"""Local paired GETs on identical synthetic posts. Never request cloud endpoints."""
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
import sys, json, math, time, random, threading, hashlib
import search_fixture as fixture
import lab,runner,requests,elastic

TARGET=fixture.TARGET
WORKER=threading.local()
def request(which,q,page=1,size=12):
    if not hasattr(WORKER,'http'):
        WORKER.http=requests.Session()
        WORKER.http.trust_env=False
    url='http://127.0.0.1:'+str(fixture.LEGACY_PORT if which=='old' else 24400)+'/api/posts'
    start=time.perf_counter_ns()
    try:
        r=WORKER.http.get(url,params=dict(q=q,page=page,size=size),timeout=35,allow_redirects=False)
        elapsed=round((time.perf_counter_ns()-start)/1e6,3)
        d=r.json().get('data') or {}
        cards=d.get('items') or []
        fingerprint=hashlib.sha256(json.dumps(cards,ensure_ascii=False,sort_keys=True).encode()).hexdigest()
        return dict(query=q,page=page,size=size,status=r.status_code,ms=elapsed,total=d.get('total'),
                    ids=[c['id'] for c in cards],cards=fingerprint,request=r.headers.get('X-Request-ID'))
    except (requests.RequestException, ValueError):
        return dict(query=q,page=page,size=size,status=0,ms=round((time.perf_counter_ns()-start)/1e6,3))

def counter(which):
    schemas=[fixture.BASE] if which=='old' else ['ms_bench_'+s for s in lab.SERVICES]
    where=','.join("'"+s+"'" for s in schemas)
    return counters_by_user(where)

def counters_by_user(where):
    raw=lab.admin(f"""SELECT coalesce(sum(COUNT_STAR),0),coalesce(sum(SUM_ROWS_EXAMINED),0)
        FROM performance_schema.events_statements_summary_by_user_by_event_name
        WHERE USER IN ({where}) AND EVENT_NAME IN ('statement/sql/select','statement/sql/delete',
        'statement/sql/insert','statement/sql/replace','statement/sql/update','statement/sql/insert_select',
        'statement/sql/delete_multi','statement/sql/update_multi','statement/sql/replace_select');""")
    return tuple(int(v) for v in raw.split('\t'))

def stats(rows,elapsed):
    ms=sorted(r['ms'] for r in rows)
    return dict(n=len(rows),p50=ms[math.ceil(.5*len(ms))-1],p95=ms[math.ceil(.95*len(ms))-1],
                p99=ms[math.ceil(.99*len(ms))-1],throughput=round(len(rows)/elapsed,2),
                mean=round(sum(ms)/len(ms),2),failures=sum(r['status']!=200 for r in rows))

def ready(count):
    session=elastic.session('bench')
    endpoint=elastic.BASE+'/erms-bench-posts/_count'
    for _ in range(160):
        runner.check()
        try:
            state=session.get(endpoint,timeout=5)
            if state.ok and state.json().get('count')==count:return
        except requests.RequestException:pass
        time.sleep(2)
    raise RuntimeError('Alias not synchronized')

def probe(dataset, *, destination=None):
    if destination is None:
        fixture.fingerprint()
    expected=12008 if dataset=='main' else 12908
    ready(expected)
    checks=[(q,1,12) for q in fixture.QUERIES]
    checks.extend((q,2,5) for q in fixture.QUERIES)
    checks.extend((q,p,2) for q in ['地铁通勤','WiFi 猫','猫','绝无匹配'] for p in [1,2,3,10000])
    checks.append(('!!!',1,12))
    rows=[]
    for q,page,size in checks:
        runner.check()
        a=request('old',q,page,size)
        b=request('new',q,page,size)
        exact=all(a.get(k)==b.get(k) for k in ('total','ids','status')) and a['status']==(400 if q=='!!!' else 200)
        rows.append(dict(match=exact,sameCardDigest=a.get('cards')==b.get('cards'),old=a,new=b))
        if not exact:print('DIFF',q,page,[(r['status'],r.get('total'),r.get('ids')) for r in (a,b)],flush=True)
    lab.write_json(destination or TARGET/f'paired-{dataset}.json',rows)
    print('identical result pages',sum(r['match'] for r in rows),'/',len(rows),'identical cards',sum(r['sameCardDigest'] for r in rows))
    if not all(r['match'] and r['sameCardDigest'] for r in rows):raise AssertionError('Check result and complete card differences')

def run(dataset):
    if dataset not in ('main','promotion','initial','fullcards','compact'):raise ValueError('Unknown scenario')
    initial=dataset=='initial'
    promo=dataset=='promotion'
    fixture.fingerprint()
    ready(12908 if promo else 12008)
    words=['河景','地铁通勤','猫','短租'] if promo else fixture.QUERIES
    if initial:words=['猫','猫 狗','整租','地铁通勤','绝无匹配']
    results={}
    out=TARGET/('search-load-'+dataset+'.json')
    for concurrency in ([1] if promo else [1,4]):
        order=[]
        for i in range(1 if initial else 6):
            values=list(words)
            random.Random(20261208+i if concurrency==1 else 303760+i).shuffle(values)
            order.extend(values)
        actors=['new','old'] if concurrency==1 else ['old','new']
        by_mode={}
        results[str(concurrency)]=by_mode
        for which in actors:
            runner.check()
            def timed(q):return request(which,q)
            with ThreadPoolExecutor(max_workers=concurrency) as pool:
                warm=list(pool.map(timed,words*(1 if initial else 2)))
                before=counter(which)
                start=time.perf_counter()
                rows=list(pool.map(timed,order))
                elapsed=time.perf_counter()-start
                after=counter(which)
            if after[0]<=before[0] or after[1]<=before[1]:raise RuntimeError('SQL statistics missing or reset')
            report=stats(rows,elapsed)
            report.update(sql=after[0]-before[0],examined=after[1]-before[1],warmup=len(warm),
                          warmupFailures=sum(r['status']!=200 for r in warm))
            print(dataset,concurrency,which,report,flush=True)
            by_mode[which]=dict(metrics=report,records=rows)
            lab.write_json(out,results)
        pairs=list(zip(by_mode['old']['records'],by_mode['new']['records'],strict=True))
        differences=[i for i,(old,new) in enumerate(pairs) if not all(old.get(k)==new.get(k) for k in ('query','status','total','ids'))]
        by_mode['mismatches']=differences
        by_mode['cardDifferences']=sum(a.get('cards')!=b.get('cards') for a,b in pairs)
        lab.write_json(out,results)
        if differences or any(by_mode[k]['metrics']['failures'] for k in actors):
            raise RuntimeError('Result mismatch. See '+out.name)

def rebuild():
    from verify_identity import Client
    c=Client('bench')
    login=c.login('demo_admin')
    es=elastic.session('bench')
    http=requests.Session()
    http.trust_env=False
    try:
        prefix=elastic.BASE+'/erms-bench-posts'
        old=next(iter(es.get(prefix+'/_alias',timeout=5).json()))
        def change(action):
            runner.check()
            start=time.perf_counter()
            r=http.post(runner.url('bench','gateway')+'/api/admin/search/posts/'+action,
                json={},headers={'Authorization':'Bearer '+login['accessToken']},timeout=105,allow_redirects=False)
            elapsed=round((time.perf_counter()-start)*1000,2)
            if r.status_code!=200:raise RuntimeError('Unexpected alias response '+str(r.status_code))
            current=next(iter(es.get(prefix+'/_alias',timeout=5).json()))
            assert current==r.json()['data']
            ready(12908)
            houses=request('new','河景')
            assert houses['total']==541,houses.get('total')
            return dict(name=current,operation=action,ms=elapsed,request=r.headers['X-Request-ID'],total=houses['total'])
        new=change('rebuild')
        assert new['name']!=old
        back=change('rollback')
        assert back['name']==old
        lab.write_json(TARGET/'promotion-index.json',dict(original=old,rebuild=new,rollback=back))
        print('Matched aliases after adding 900 mixed-visibility promotions',new['ms'],back['ms'],flush=True)
    finally:c.logout(login['refreshToken'])

if __name__=='__main__':
    if sys.argv[1]=='rebuild':rebuild()
    elif sys.argv[1]=='probe':probe(sys.argv[2])
    else:run(sys.argv[1])
