"""Read-only loopback business probes; re-run on an identical, quiescent migrated snapshot."""
import argparse, json, math, threading, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import quote
import requests
import lab

EVIDENCE=lab.ROOT.parent/'EnjoyRent微服务改造/证据'
QUERY=['阳台','厨房','书桌','租','窗边','杭州','不存在的合成词','整租','办公区']
def measure(port,name,ph,label=''):
    local=threading.local()
    def req(url, auth=None, body=None):
        if not hasattr(local,'worker'):
            local.worker=requests.Session()
            local.worker.trust_env=False
        headers={'Authorization':'Bearer '+auth} if auth else {}
        return local.worker.request('GET' if body is None else 'POST','http://127.0.0.1:'+str(port)+url,
                 json=body,headers=headers,timeout=12,allow_redirects=False)
    accounts={}
    result={'port':port,'fixture':'7 properties 9 units 9 posts','warmup':12,'concurrency':4,
            'samples':108,'cases':{},'roles':{},'auth':{}}
    try:
        for role in ('tenant','owner','creator','admin'):
            response=req('/api/auth/login',body=dict(username='demo_'+role,password=lab.config()['DEMO_PASSWORD']))
            assert response.status_code==200,(role,response.status_code)
            session=accounts[role]=response.json()['data']
            auth=session['accessToken']
            me=req('/api/me',auth)
            assert me.status_code==200
            roles=me.json()['data']['roles']
            assert role.upper() in roles
            checks={'me':me.status_code,'roles':roles}
            for resource in ['/api/admin/accounts','/api/owner/coupon-campaigns','/api/creator/overview']:
                checks[resource]=req(resource,auth).status_code
            result['roles'][role]=checks
        token=accounts['tenant']['accessToken']
        result['auth']['anonymous']=req('/api/me').status_code
        result['auth']['forgedIdentity']=req('/api/me','invalid').status_code
        for key,path in [('search','/api/posts?q='),('discovery','/api/discovery/posts'),
                         ('me','/api/me'),('activity','/api/activity-notifications'),('favorites','/api/favorites'),
                         ('agentInventory','/api/rent-assistant/inventory?after=0')]:
            def sample(i):
                start=time.perf_counter_ns()
                try:
                    res=req(path+(quote(QUERY[i%len(QUERY)]) if key=='search' else ''),
                           None if key in ('search','discovery') else token)
                    success=res.status_code==200 and res.json().get('code')==0
                    return {'ms':round((time.perf_counter_ns()-start)/1e6,3),'status':res.status_code,'success':success,'request':res.headers.get('X-Request-ID')}
                except requests.RequestException:
                    return {'ms':round((time.perf_counter_ns()-start)/1e6,3),'status':0,'success':False}
            with ThreadPoolExecutor(max_workers=result['concurrency']) as pool:
                list(pool.map(sample,range(result['warmup'])))
                before=counters(name)
                stamp=time.perf_counter()
                rows=list(pool.map(sample,range(result['samples'])))
                duration=time.perf_counter()-stamp
                after=counters(name)
            lat=sorted(s['ms'] for s in rows)
            checks={f'p{x}':lat[math.ceil(x/100*len(lat))-1] for x in (50,95,99)}
            checks.update(throughput=round(len(rows)/duration,2),failures=sum(not r['success'] for r in rows),
                sql=after[0]-before[0],examined=after[1]-before[1],statuses={s:sum(row["status"]==s for row in rows) for s in set(row['status'] for row in rows)})
            print(key,checks,flush=True)
            result['cases'][key]={**checks,'records':rows}
        for i,text in enumerate(QUERY):
            resp=req('/api/posts?q='+quote(text))
            data=resp.json().get('data') or {}
            result.setdefault('searchIds',{})[text]=dict(total=data.get('total'),ids=[x['id'] for x in data.get('items',[])])
        result['auth']['symbols']=req('/api/posts?q=%21%21%21').status_code
    finally:
        for role,account in accounts.items():
            st=req('/api/auth/logout',body={'refreshToken':account['refreshToken']}).status_code
            result['auth'][role]={'logout':st,'reuse':req('/api/me',account['accessToken']).status_code}
        dest=EVIDENCE/ph
        dest.mkdir(exist_ok=True,parents=True)
        lab.write_json(dest/(name+'-http'+('-'+label if label else '')+'.json'),result)

def counters(name):
    schemas=['ms_base'] if name=='base' else ['ms_'+name+'_'+s for s in lab.SERVICES]
    where=','.join("'"+s+"'" for s in schemas)
    # No resetting shared performance counters. Background work in these schemas is included.
    raw=lab.admin(f"""SELECT coalesce(sum(COUNT_STAR),0),coalesce(sum(SUM_ROWS_EXAMINED),0)
        FROM performance_schema.events_statements_summary_by_digest
        WHERE SCHEMA_NAME IN ({where}) AND DIGEST_TEXT REGEXP '^(SELECT|INSERT|DELETE|UPDATE|REPLACE)';""")
    return tuple(int(x) for x in raw.split('\t'))

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('env',choices=['base',*lab.SERVER_ENVS])
    p.add_argument('--label',choices=['jit','final','repeat','cold','jit2','before','after'])
    args=p.parse_args()
    which=args.env
    measure({'base':23888,'test':24200,'exercise':24300,'bench':24400,'dev':24100}[which],which,'00' if which=='base' else '06',args.label)
