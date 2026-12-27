"""End-to-end identity checks with synthetic accounts only. Values in the report are redacted by construction."""
import secrets,sys,json,time,uuid,re,requests
from concurrent.futures import ThreadPoolExecutor
import lab,mailbox,runner
from lab import config,connect,LOCAL,ROOT

class Client:
    def __init__(self,env):
        self.env=env
        self.base=runner.url(env,'gateway')
        self.out=[]
    def request(self,label,route,status=200,token=None,body=None,headers=None,endpoint=None,method=None,**kwargs):
        runner.check()
        s=requests.Session()
        s.trust_env=False
        headers=dict(headers or {})
        if token:headers['Authorization']='Bearer '+token
        start=time.perf_counter()
        r=s.request(method or ('GET' if body is None else 'POST'),(endpoint or self.base)+route,headers=headers,json=body,
                    timeout=15,allow_redirects=False,**kwargs)
        elapsed=round(1000*(time.perf_counter()-start),2)
        entry=dict(case=label,status=r.status_code,ms=elapsed,request=r.headers.get('X-Request-ID'))
        self.out.append(entry)
        print(label,entry['status'],elapsed,flush=True)
        if status and r.status_code not in ([status] if type(status)==int else status):
            raise AssertionError((label,status,r.status_code))
        return r
    def login(self,user='demo_tenant',pw=None):
        r=self.request('login','/api/auth/login',body={'username':user,'password':pw or config()['DEMO_PASSWORD']})
        return r.json()['data']
    def logout(self,token):self.request('logout','/api/auth/logout',body={'refreshToken':token})
    def save(self,file):
        out=ROOT.parent/'EnjoyRent微服务改造/证据/01'
        out.mkdir(parents=True,exist_ok=True)
        lab.write_json(out/(file+'-'+self.env+'.json'),self.out)
def account():
    return dict(username='synth_'+secrets.token_hex(6),password=secrets.token_hex(12),
                email=secrets.token_hex(10)+'@example.invalid')
def issue(client,record,label='mail',status=200):
    r=client.request(label,'/api/auth/register/email-code',body={'email':record['email']},status=status)
    assert record['email'] not in r.text
    if status==200:
        info=r.json()['data']
        assert set(info)=={'batchId','resendIn','expiresIn'} and info['resendIn']==60 and info['expiresIn']==300
        record['batchId']=info['batchId']
        record['code']=mailbox.take(client.env,record['email'].lower().strip())
        assert record['code'] not in r.text
def auth(env):
    c=Client(env)
    other='dev' if env=='test' else 'test'
    r=c.request
    dbname='ms_'+env+'_user'
    r('anonymous','/api/me',401)
    r('inject','/api/me',401,headers={'X-Er-Delegation':'invalid','X-User-Id':'1','X-Roles':'ADMIN'})
    r('direct','/api/me',401,endpoint=runner.url(env,'user'))
    r('directAuth','/api/auth/login',401,body={},endpoint=runner.url(env,'user'))
    r('forged','/api/me',401,'invalid')
    for role in ('owner','admin','creator','tenant'):
        login=c.login('demo_'+role)
        token=login['accessToken']
        me=r('me-'+role,'/api/me',token=token)
        assert role.upper() in me.json()['data']['roles']
        assert login['user']==me.json()['data']
        if role=='tenant':
            r('roleDenied','/api/admin/accounts',403,token)
            r('wrongEnv','/api/me',401,token,endpoint=runner.url(other,'gateway'))
            r('refreshIsNotAccess','/api/me',401,login['refreshToken'])
        c.logout(login['refreshToken'])
        r('revoked','/api/me',401,token)
    original=c.login()
    rotated=r('normalRefresh','/api/auth/refresh',body={'refreshToken':original['refreshToken']}).json()['data']
    assert rotated['refreshToken']!=original['refreshToken']
    r('afterRefresh','/api/me',token=rotated['accessToken'])
    c.logout(rotated['refreshToken'])
    login=c.login()
    with ThreadPoolExecutor(2) as pool:
        def rotate(i):
            return r('concurrentRefresh','/api/auth/refresh',None,body={'refreshToken':login['refreshToken']})
        replies=list(pool.map(rotate,range(2)))
    assert sum(x.status_code==200 for x in replies)<=1
    assert all(x.status_code in (200,401) for x in replies)
    r('reuseRevokes','/api/me',401,login['accessToken'])
    for x in replies:
        if x.ok:r('rotatedRevoked','/api/me',401,x.json()['data']['accessToken'])
    c.save('sessions')
def registration(env):
    c=Client(env)
    r=c.request
    def submit(d,status=400,label='register'):
        return r(label,'/api/auth/register',status,body=d)
    item=account()
    submit(item,label='missing')
    issue(c,item)
    issue(c,item,'retryTooSoon',429)
    submit(dict(item,email=account()['email']),label='wrongAddress')
    submit(dict(item,batchId=str(uuid.uuid4())),label='wrongBatch')
    failure='000000' if item['code']!='000000' else '000001'
    for i in range(5):submit(dict(item,code=failure),label='wrongCode')
    submit(item,label='locked')
    bad=account()
    bad['email']='undeliverable-'+bad['email']
    issue(c,bad,'undeliverable',503)
    issue(c,dict(email='no-forward@invalid.local'),'externalBlocked',503)
    with connect('ms_'+env+'_user',autocommit=True) as db,db.cursor() as cur:
        cur.execute('SELECT attempts,state,LENGTH(code_digest) FROM registration_challenge WHERE batch_id=%s',(item['batchId'],))
        assert cur.fetchone()==(5,'LOCKED',32)
        item=account()
        issue(c,item)
        cur.execute('UPDATE registration_challenge SET expires_at=NOW(3)-INTERVAL 1 SECOND WHERE batch_id=%s',(item['batchId'],))
        submit(item,label='expired')
        cur.execute('UPDATE registration_challenge SET created_at=NOW(3)-INTERVAL 6 MINUTE WHERE batch_id=%s',(item['batchId'],))
        old=item.copy()
        issue(c,item,'resend')
        submit(old,label='oldBatch')
        with ThreadPoolExecutor(5) as pool:
            results=list(pool.map(lambda i:submit(dict(item,username=item['username']+str(i)),None,'concurrentRegister'),range(5)))
        assert sorted(x.status_code for x in results)==[201,400,400,400,400]
        idx=next(i for i,x in enumerate(results) if x.status_code==201)
        user=item['username']+str(idx)
        cur.execute('SELECT COUNT(*) FROM verified_email WHERE email=%s',(item['email'],))
        assert cur.fetchone()==(1,)
        submit(item,label='replay')
        cur.execute('UPDATE registration_challenge SET created_at=NOW(3)-INTERVAL 2 MINUTE WHERE batch_id=%s',(item['batchId'],))
        issue(c,item,'repeatAddress')
        submit(dict(item,email=item['email'].upper()),409,'duplicateVerified')
        cur.execute('SELECT COUNT(*) FROM app_user WHERE username=%s',(item['username'],))
        assert cur.fetchone()==(0,)
        login=c.login(user,item['password'])
        r('newAccount','/api/me',token=login['accessToken'])
        cur.execute('UPDATE app_user SET enabled=0 WHERE username=%s',(user,))
        try:r('disabled','/api/me',401,login['accessToken'])
        finally:cur.execute('UPDATE app_user SET enabled=1 WHERE username=%s',(user,))
        c.logout(login['refreshToken'])
    c.save('email')
def attachments(env):
    import io
    from PIL import Image
    c=Client(env)
    a=c.login()
    b=c.login("demo_creator")
    admin=c.login("demo_admin")
    for purpose in ("PUBLIC_IMAGE","OWNER_IDENTITY"):
        buf=io.BytesIO()
        Image.new('RGB',(160,120),(75,123,102)).save(buf,format="PNG")
        res=c.request("upload-"+purpose,"/api/files",[200,201],a["accessToken"],method="POST",
            files={"file":("public-sample.png",buf.getvalue(),"image/png")},data={"purpose":purpose})
        url="/api/files/"+str(res.json()["data"]["id"])+"/content"
        c.request("ownerRead",url,token=a['accessToken'])
        c.request("adminRead",url,token=admin['accessToken'])
        expected=200 if purpose=="PUBLIC_IMAGE" else 404
        c.request("otherRead",url,expected,b['accessToken'])
        c.request("anonymousRead",url,expected)
        c.request("anonymousHead",url,expected,method="HEAD")
    for token in [a,b,admin]:c.logout(token['refreshToken'])
    c.save('files')
def delegated(env):
    c=Client(env)
    r=c.request
    prefix='/api/agent/v1'
    sessions=prefix+'/sessions'
    r('noAuth',sessions,401)
    a=c.login()
    b=c.login('demo_creator')
    ta=a['accessToken']
    tb=b['accessToken']
    local=runner.url(env,'agent')
    r('agentNoDirectAccess',sessions,401,ta,endpoint=local)
    r('agentNoDirectForgery',sessions,401,headers={'X-Er-Delegation':'fake'},endpoint=local)
    r('badSource',sessions,503,ta,headers={'X-Rent-Source':'demo'})
    r('foreignPost',sessions,403,ta,{},headers={'Origin':'https://not.localhost'})
    before=(LOCAL/env/'logs/gateway.log').stat().st_size
    origin=runner.url(env,'web')
    headers={'Origin':origin,'X-Rent-Source':'enjoyrent'}
    doc=r('newSession',sessions,200,ta,{},headers,origin).json()
    sid=doc['sessionId']
    assert doc['profile']=='enjoyrent'
    view=sessions+'/'+sid
    r('savedSession',view,200,ta)
    r('otherUser',view,404,tb)
    assert sid not in r('otherHistory',sessions,200,tb).text
    r('wrongEnvironment',view,401,ta,endpoint=runner.url('test' if env=='dev' else 'dev','gateway'))
    c.logout(a['refreshToken'])
    r('afterLogout',view,401,ta)
    a=c.login()
    assert r('resumeAfterLogin',view,200,a['accessToken']).json()['sessionId']==sid
    c.logout(a['refreshToken'])
    c.logout(b['refreshToken'])
    time.sleep(.4)
    def read_log(service,offset=0):
        with (LOCAL/env/'logs'/(service+'.log')).open('rb') as log:
            log.seek(offset)
            return log.read().decode('utf8',errors='replace').splitlines()
    edge=read_log('gateway',before)
    users=read_log('user')
    agent=read_log('agent')
    for row in c.out:
        if row['case'] in ['newSession','savedSession','otherUser','otherHistory','resumeAfterLogin']:
            key=row['request']
            counts=[sum(key in line and term in line for line in log) for log,term in
                  [(edge,'sessionCalls=1'),(users,'redisCalls=1 sqlCalls=1'),(agent,'callbacks=0 meCalls=0')]]
            assert counts==[1,1,1],(row['case'],counts)
            row.update(userCalls=1,redis=1,sql=1,agentMe=0)
    c.save('delegation')
def roles(env):
    import io
    from PIL import Image
    import checkpoint
    from demo import demo_identity
    c=Client(env)
    r=c.request
    user=account()
    issue(c,user)
    r('newTenant','/api/auth/register',201,body=user)
    a=c.login(user['username'],user['password'])
    admin=c.login('demo_admin')
    ta=a['accessToken']
    tb=admin['accessToken']
    uid=a['user']['id']
    def upload(purpose):
        data=io.BytesIO()
        Image.new('RGB',(100,100),(secrets.randbelow(255),112,113)).save(data,format='PNG')
        return r('proof','/api/files',201,ta,method='POST',files={'file':('sample.png',data.getvalue(),'image/png')},
             data={'purpose':purpose}).json()['data']['id']
    def permission(expected):
        who=r('latestRoles','/api/me',200,ta).json()['data']
        assert sorted(who['roles'])==sorted(expected)
    r('profile','/api/profile',200,ta,{'displayName':'演示公开名片','bio':'合成资料',
            'email':'synthetic-profile@example.invalid','contact':'仅测试'},method='PUT')
    pub=r('publicProfile',f'/api/users/{uid}/profile').json()['data']
    assert not set(pub).intersection({'email','contact'}) and pub['displayName']=='演示公开名片'
    app={'requestId':str(uuid.uuid4()),'housing':{'certificateFileIds':[upload('PROPERTY_OWNERSHIP')],
        'certificateNumber':'SYN-'+str(uid),'propertyLocation':'测试园区合成住宅'+str(uid)},
        'legalName':'演示林舟','identityFileIds':[upload('OWNER_IDENTITY'),upload('OWNER_IDENTITY')]}
    owner=r('ownerSubmit','/api/owner-applications',201,ta,app).json()['data']
    assert owner==r('ownerReplay','/api/owner-applications',201,ta,app).json()['data']
    identity='/api/admin/owner-applications/'+str(owner['id'])+'/review'
    housing='/api/admin/housing-applications/'+str(owner['firstHousing']['id'])+'/review'
    decision={'approve':True,'reason':'隔离验证使用合成资料'}
    r('wrongReviewer',identity,403,ta,decision)
    with connect('ms_'+env+'_user') as db,db.cursor() as cur:
        cur.execute("SELECT p.user_id,p.verified_owner_id FROM owner_profile p JOIN app_user u ON p.user_id=u.id WHERE username='demo_owner'")
        base,original=cur.fetchone()
    accepted=r('identityReview',identity,200,tb,dict(decision,identityNumber=demo_identity(base))).json()['data']
    assert accepted['verifiedOwnerId']==original
    permission(['TENANT'])
    r('noEarlyAccess','/api/owner/housing-applications',403,ta)
    r('housingReview',housing,200,tb,decision)
    r('repeatReview',housing,409,tb,decision)
    permission(['TENANT','OWNER'])
    r('housingNowAvailable','/api/owner/housing-applications?available=true',200,ta)
    creator=r('creatorApply','/api/me/creator-enrollment',[200,201],ta,
        {'displayName':'合成作者','bio':'测试样稿','agreeRules':True,'sampleType':'DRAFT',
         'draftTitle':'看房记','draftBody':'窗边书桌适合阅读，记得带卷尺测量宽度。','requestId':str(uuid.uuid4())}).json()['data']
    r('grantCreator','/api/admin/creator-applications/'+str(creator['id'])+'/review',200,tb,decision)
    permission(['TENANT','OWNER','CREATOR'])
    url='/api/admin/accounts/'+str(uid)+'/status'
    block={'enabled':False,'revision':0,'reason':'测试禁用与即时撤销'}
    result=r('disable',url,200,tb,block,method='PUT').json()['data']
    r('blockedImmediately','/api/me',401,ta)
    r('restore',url,200,tb,dict(block,enabled=True,revision=result['revision']),method='PUT')
    r('staleSessionRevoked','/api/me',401,ta)
    c.logout(admin['refreshToken'])
    with connect('ms_'+env+'_user',autocommit=True) as db,db.cursor() as cur:
        for i in range(90):
            cur.execute("SELECT status,CAST(payload_json AS CHAR) FROM domain_event_outbox WHERE event_type='ProfileChanged' AND aggregate_id=%s ORDER BY aggregate_version",(uid,))
            facts=cur.fetchall()
            if len(facts)==6 and all(s=='SENT' for s,payload in facts):break
            time.sleep(.25)
        assert len(facts)==6 and all(s=='SENT' for s,payload in facts)
        for status,payload in facts:
            assert all(k not in payload for k in ('email','contact','password','identity','certificate'))
    c.out.append({'case':'ownerIdPreservedAndProfileEventsSent','events':len(facts),'status':'OK'})
    c.save('review')
if __name__=='__main__':
    for task in sys.argv[2:]:{'auth':auth,'email':registration,'files':attachments,'agent':delegated,'roles':roles}[task](sys.argv[1])
