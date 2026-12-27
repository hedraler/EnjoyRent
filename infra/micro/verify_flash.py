"""1,000 simulated tenants through the normal gateway. Only test environment, no session data on disk."""
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime,timezone
import math,secrets,requests,threading,time,json,re,sys
import lab,runner,checkpoint
from coupon_bridge import instance,keys
from verify_coupons import draft
BASE=runner.url("test","gateway")+"/api/"
OUT=checkpoint.EVIDENCE.parent/'04'
local=threading.local()
timings=[]
def metrics(values):
    values=sorted(values)
    return {str(p):values[math.ceil(len(values)*p/100)-1] for p in (50,95,99,100)}
run=secrets.token_hex(4)
# A repeated benchmark retains the first run and reuses only its synthetic fixture.
repeat = sys.argv[1:] == ['--repeat']
if repeat:
    BASELINE = json.loads((OUT/'flash-test.json').read_text('utf8'))
    assert BASELINE['environment'] == 'test' and BASELINE['clients'] == 1000
    assert re.fullmatch('[0-9a-f]{8}', BASELINE['run'])
    OUT = OUT.parent/'06'/('flash-'+run)
    OUT.mkdir(exist_ok=False, parents=True)
start=time.monotonic()
def progress(step,done):
    runner.check()
    print(step,done,'seconds',round(time.monotonic()-start),flush=True)
    lab.write_json(OUT/'flash-progress.json',dict(step=step,done=done,elapsed=round(time.monotonic()-start),
                   at=datetime.now(timezone.utc).isoformat()))
def request(url,body=None,user=None):
    if not hasattr(local,'session'):
        local.session=requests.Session()
        local.session.trust_env=False
    headers={} if user is None else {'Authorization':'Bearer '+user['accessToken']}
    for attempt in range(12):
        start_check=time.perf_counter()
        runner.check()
        sending=time.perf_counter()
        try:
            r=local.session.post(BASE+url,headers=headers,json=body,timeout=14,allow_redirects=False)
        except requests.RequestException:
            if url.startswith(('coupon-campaigns','auth/login')):time.sleep(1);continue
            raise
        if url.startswith('coupon-campaigns/'):
            request_id=r.headers['X-Request-ID']
            assert re.fullmatch('[a-f0-9-]{36}',request_id)
            timings.append((request_id,r.status_code,(sending-start_check)*1000,(time.perf_counter()-sending)*1000))
        if r.status_code==429:
            time.sleep(6 if 'login' in url else 1.1); continue
        if r.status_code!=200:raise AssertionError((url,r.status_code))
        return r.json().get('data')
    raise AssertionError('Rate limit not resolved')
def seed():
    # Use the local synthetic account's BCrypt hash entirely within the test schema.
    group=BASELINE['run'] if repeat else run
    users=[f'qa{group}_{n:04d}' for n in range(1000)]
    if repeat:
        with lab.connect('ms_test_user') as db,db.cursor() as cur:
            cur.execute("""SELECT u.username FROM app_user u JOIN user_role r ON r.user_id=u.id
                          WHERE LEFT(u.username,11)=%s AND u.enabled=1 AND r.role='TENANT'
                          ORDER BY u.username""", ('qa'+group+'_',))
            assert [r[0] for r in cur.fetchall()]==users
        return users
    with lab.connect('ms_test_user') as db,db.cursor() as cur:
        cur.executemany("""INSERT INTO app_user(username,password_hash,enabled)
                        SELECT %s,password_hash,1 FROM app_user WHERE username='demo_tenant'""",[(u,) for u in users])
        cur.execute("""INSERT INTO user_role(user_id,role) SELECT id,'TENANT' FROM app_user
            WHERE LEFT(username,11)=%s""",('qa'+run+'_',))
        assert cur.rowcount==1000
        db.commit()
    return users

def verify():
    runner.check()
    users=seed()
    login_secret=lab.config()['DEMO_PASSWORD']
    def login(name):return request('auth/login',dict(username=name,password=login_secret))
    sessions=[]
    with ThreadPoolExecutor(7) as pool:
        for offset in range(0,1000,55):
            batch=time.monotonic()
            sessions.extend(pool.map(login,users[offset:offset+55]))
            progress('login',len(sessions))
            if len(sessions)<1000:
                while time.monotonic()-batch<61.5:
                    runner.check()
                    time.sleep(.5)
    assert len({s['user']['id'] for s in sessions})==1000
    owner=login('demo_owner')
    campaign=request('owner/coupon-campaigns',draft(total=100,name='千人领券 · 新租特惠'),owner)
    cid=campaign['id']
    with ThreadPoolExecutor(12) as pool:
        def refresh(s):return request('auth/refresh',dict(refreshToken=s['refreshToken']))
        sessions=list(pool.map(refresh,sessions))
    progress('sessions',len(sessions))
    request('owner/coupon-campaigns/'+str(cid)+'/publish?version='+str(campaign['version']),None,owner)
    def claim(session):
        t=time.perf_counter()
        result=request('coupon-campaigns/'+str(cid)+'/claims',None,session)
        return result['status'],result.get('claimId'),(time.perf_counter()-t)*1000
    begin=time.perf_counter()
    with ThreadPoolExecutor(48) as pool:
        results=list(pool.map(claim,sessions))
    elapsed=time.perf_counter()-begin
    progress('admission',1000)
    counts=Counter(r[0] for r in results)
    assert counts=={'PROCESSING':100,'SOLD_OUT':900},counts
    assert len({r[1] for r in results if r[1]})==100
    redis=instance('test')
    k=keys('test',cid)
    with lab.connect('ms_test_trade',autocommit=True) as db,db.cursor() as cur:
        for attempt in range(180):
            runner.check()
            cur.execute("SELECT COUNT(*),COUNT(DISTINCT tenant_user_id),COUNT(DISTINCT claim_id) FROM user_coupon WHERE campaign_id=%s",(cid,))
            counts_db=cur.fetchone()
            if counts_db==(100,100,100) and redis.xpending(k[3],'issuers')['pending']==0:break
            time.sleep(.5)
        assert counts_db==(100,100,100) and redis.xpending(k[3],'issuers')['pending']==0
        cur.execute("SELECT remaining FROM coupon_campaign WHERE id=%s",(cid,));assert cur.fetchone()==(0,)
        cur.execute("SELECT status,count(*) FROM coupon_claim WHERE campaign_id=%s GROUP BY status",(cid,))
        assert cur.fetchall()==(('SUCCESS',100),)
        cur.execute('SELECT tenant_user_id,claim_id FROM user_coupon WHERE campaign_id=%s',(cid,))
        actual=dict(cur.fetchall())
        assert all(actual.get(s['user']['id'])==r[1] for s,r in zip(sessions,results))
        assert int(redis.get(k[1]))==0 and redis.xlen(k[3])==100
    times=sorted(r[2] for r in results)
    delivered=[r for r in timings if r[1]==200]
    assert len(delivered)==1000 and len({r[0] for r in delivered})==1000
    report=dict(environment='test',run=run,fixture=BASELINE['run'] if repeat else run,campaign=cid,login='gateway, 55/minute then refresh',clients=1000,
        parallel=48,seconds=elapsed,qps=1000/elapsed,http=counts,issued=100,uniqueTenants=100,remaining=0,pending=0,
        latencyMs=metrics(times),checkMs=metrics(t[2] for t in delivered),httpMs=metrics(t[3] for t in delivered),
        requestIds=[t[0] for t in delivered],attempts=Counter(t[1] for t in timings),checks='local assertion check before each HTTP attempt')
    lab.write_json(OUT/'flash-test.json',report)
    with ThreadPoolExecutor(8) as pool:
        list(pool.map(lambda s:request('auth/logout',dict(refreshToken=s['refreshToken'])),sessions+[owner]))
    progress('verified',1000)
    print('PASS',{k:v for k,v in report.items() if k!='requestIds'})
if __name__=='__main__':
    if sys.argv[1:] and not repeat:raise SystemExit('Usage: verify_flash.py [--repeat]')
    verify()
