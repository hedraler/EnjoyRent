"""Isolated end-to-end SSE replay. Never give the test process provider credentials.
Uses the real gateway, auth, ES, Milvus and verification callbacks. Only model numbers
are replayed by exact digest. Separate temporary session store, no booking writes.
"""
import math
import socket
from verify_cloud import (activate, authenticated, probe, CASES, OUT, BASE, Snapshot,
    configured, lab, runner, os, sys, asyncio, json, time, cloud, Path, traceback, logging)
from verify_agent_recovery import Recordings


def history(env):
    archive=json.loads((OUT/f'05/cloud-{env}.json').read_text('utf8'))
    assert archive['passed'] and archive['plan']['environment']==env
    return archive


def serve(env):
    assert env in lab.ENVS and os.environ['RENT_ENV']==env
    assert os.environ.get('RENT_REPLAY_ONLY')=='1'
    assert not os.environ.get('RENT_MODEL_SECRET') and not os.environ.get('DASHSCOPE_API_KEY')
    def local(event,args):
        if event=='socket.connect' and isinstance(args[1],tuple):
            if args[1][0] not in ('127.0.0.1','::1'):
                raise PermissionError('Replay permits only loopback')
    sys.addaudithook(local)
    async def no_http(*args,**kwargs):
        raise RuntimeError('Provider transport disabled')
    model=Recordings()
    cloud._request=no_http
    cloud.SearchClient=lambda: model
    import uvicorn
    from backend.app import app
    @app.middleware('http')
    async def label(request,call_next):
        response=await call_next(request)
        response.headers['X-ER-Measurement']='numeric-replay'
        return response
    uvicorn.run(app,host='127.0.0.1',port=runner.port(env,'agent'),access_log=False,proxy_headers=False)


def distribution(values):
    values=sorted(values)
    return {f'p{p}':round(values[math.ceil(len(values)*p/100)-1],3) for p in (50,95,99)}


async def measure(env):
    saved=history(env)
    projection=configured()
    assert projection.active()
    report=dict(environment=env,mode='numeric-replay',modelNetworkDisabled=True,
        endpoints=['gateway','user','agent','search','elasticsearch','milvus','property','trade'],
        workload='two archived prompts per environment, equal weight, fresh sessions',
        timing='SSE from POST runs until completed, session creation excluded',groups=[])
    async with authenticated(env) as (client,tokens):
        health=await client.get(BASE+'/health')
        assert health.headers.get('X-ER-Measurement')=='numeric-replay'
        docs=[projection.decode(x) for x in (await Snapshot(client,tokens['admin'])(0))['items']]
        for size in [1,4]:
            async def group(n):
                # Each initial session is ready before timing starts. A run always has a new id.
                from verify_cloud import auth
                async def session():
                    result=await client.post(BASE+'/sessions',headers=auth(tokens['tenant']),json={})
                    result.raise_for_status()
                    return result.json()
                sessions=[]
                for start in range(0,n,4):
                    sessions.extend(await asyncio.gather(*[session() for i in range(start,min(n,start+4))]))
                lock=asyncio.Semaphore(size)
                async def one(i):
                    async with lock:
                        index=i%2
                        case=CASES[env][index]
                        view,row=await probe(client,tokens['tenant'],case[1],sessions[i])
                        spec=saved['plan']['cases'][index]
                        tr=row['retrieval']
                        assert row['status']=='completed' and not row['issues'] and row['usage']['calls']==0
                        assert set(tr['vectorIds'])==set(spec['expected']) and tr['reranker']==('price_order' if spec['order']=='rent' else 'cloud/qwen3-rerank')
                        assert tr['rankedIds']==saved['queries'][index]['retrieval']['rankedIds']
                        assert tr['stale']==0 and tr['removed']==0 and row['evidence']['pricesMatch']
                        fresh={d.uid:d.original for d in docs}
                        for unit in view['units']:
                            uid=unit['unitId']
                            assert uid in spec['expected']
                            assert all(fresh[uid][k]==unit[k] for k in ('propertyId','revision','monthlyRentFen'))
                        assert len(row['shown'])==3 and view['filters']['order']==spec['order']
                        if spec['order']!='rent':
                            tr['reranker']='recording/qwen3-rerank'
                        tr['vectorBackend']='milvus-standalone/recording/text-embedding-v4'
                        return dict(mode='numeric-replay',case=case[0],requestId=row['requestId'],runId=row['runId'],
                            firstAnswerMs=row['firstAnswerMs'],totalMs=row['totalMs'],retrieval=tr,
                            steps=row['steps'],shown=[u['unitId'] for u in row['shown']],calls=0,
                            relevantAt3=len({int(u['unitId']) for u in row['shown']}&set(spec['reference'])))
                stamp=time.perf_counter()
                items=await asyncio.gather(*(one(i) for i in range(n)))
                return items, time.perf_counter()-stamp
            warmup=8
            count=48
            await group(warmup)
            records,seconds=await group(count)
            assert len(set(r['runId'] for r in records))==count
            summary=dict(concurrency=size,warmup=warmup,n=count,seconds=round(seconds,3),
                throughput=round(count/seconds,3),firstAnswerMs=distribution(r['firstAnswerMs'] for r in records),
                totalMs=distribution(r['totalMs'] for r in records),
                relevantAt3=sum(r['relevantAt3'] for r in records),
                failures=0,staleShown=0,hardViolations=0,
                retrieval={k:distribution(r['retrieval']['timingsMs'][k] for r in records)
                           for k in records[0]['retrieval']['timingsMs']})
            report['groups'].append(dict(summary=summary,records=records))
            print('NUMERIC REPLAY',env,size,summary['firstAnswerMs'],summary['totalMs'],summary['throughput'],flush=True)
    return report


def run(env):
    activate(env)
    agent=runner.path(env,'agent')
    assert runner.owned(agent) and runner.ready(env,'agent')
    cmd,tag,variables,cwd=runner.info(env,'agent')
    cmd=cmd[:cmd.index('-m')]+[str(Path(__file__).resolve()),'server',env]
    variables.pop('RENT_MODEL_SECRET',None)
    variables.pop("RENT_AGENT_POSTGRES_URL",None)
    variables.update(RENT_REPLAY_ONLY='1',RENT_RATE_LIMIT='300', RENT_VECTORS="cloud", RENT_RERANK="1",
        RENT_REPLAY_CAPTURE=str(lab.LOCAL/env/"agent/replay"),
        RENT_RUNTIME=str(lab.LOCAL/env/'replay-bench'/tag))
    runner.stop(agent)
    try:
        runner.check()
        with socket.socket() as s:
            assert s.connect_ex(('127.0.0.1',runner.port(env,'agent')))!=0
        runner.launch(env,'agent',cmd,tag,variables,cwd,agent)
        for _ in range(70):
            runner.check()
            if runner.owned(agent) and runner.ready(env,'agent'):break
            time.sleep(.5)
        else:raise RuntimeError('Replay process did not start')
        report=asyncio.run(measure(env))
    finally:
        runner.stop(agent)
        runner.check()
        runner.start(env,'agent')
    report.update(serviceRestored=True)
    lab.write_json(OUT/f'06/agent-replay-{env}.json',report)


if __name__=='__main__':
    if not __debug__:raise SystemExit('Requires assertions')
    try:
        if sys.argv[1]=='server':serve(sys.argv[2])
        else:
            logging.disable(logging.CRITICAL)
            run(sys.argv[1])
    except Exception as exc:
        print('FAILED',type(exc).__name__,[(Path(x.filename).name,x.lineno) for x in traceback.extract_tb(exc.__traceback__)][-12:])
        sys.exit(1)
