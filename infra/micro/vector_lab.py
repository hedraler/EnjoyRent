"""One standalone server, isolated index roles. Bootstrap secrets stay in the protected lab."""
from __future__ import annotations
import os,sys,secrets,json,logging,time,hashlib,zipfile,io,contextlib
import lab,runner
from pathlib import Path
from importlib.metadata import version

URI='http://127.0.0.1:29530'
OUT=lab.ROOT.parent/'EnjoyRent微服务改造/证据/05'
OUT.mkdir(exist_ok=True)
NAME='erms_'
def service(env):
    if env not in lab.ENVS:raise ValueError()
    return dict(uri=URI,db_name=NAME+env,user=NAME+env+'_index',
        password=(lab.LOCAL/env/'keys/vector.key').read_text('ascii'),timeout=7)
def prepare():
    runner.check()
    cfg=lab.config()
    path=lab.LOCAL/'milvus-user.yaml'
    spec={'common':{'security':{'authorizationEnabled':True,'adminAuthEnabled':True,
            'defaultRootPassword':cfg['MILVUS_PASSWORD']}},
          'minio':{'accessKeyID':'erobjects','secretAccessKey':cfg['MINIO_PASSWORD']},
          'log':{'level':'warn'}}
    if not path.exists():
        with path.open('x',encoding='ascii') as f:json.dump(spec,f,indent=2)
    if json.loads(path.read_text('ascii'))!=spec:raise RuntimeError('Check existing local vector settings')
    for env in lab.ENVS:
        key=lab.LOCAL/env/'keys/vector.key'
        if not key.exists():
            with key.open('x') as f:f.write(secrets.token_hex(20))
    assert service('dev')['password']!=service('test')['password']
def check_backup():
    sys.path.insert(0,str(lab.SCRIPTS/'database'))
    from protection import protect
    saved=lab.ROOT.parent/'EnjoyRent微服务改造/.local/pre-20261218/private.zip.dpapi'
    if not saved.exists():return
    f=io.BytesIO(protect(saved.read_bytes(),decrypt=True))
    folders={}
    with zipfile.ZipFile(f) as archive:
        for name in archive.namelist():
            if '/rent.db/' not in name:continue
            data=archive.read(name)
            path=lab.ROOT.parent/name
            if not path.is_relative_to(lab.AGENT/'runtime'):raise ValueError()
            folder=name.split('/rent.db/')[0]
            files=folders.setdefault(folder,{'files':0,'bytes':0,'identical':0})
            files['files']+=1
            files['bytes']+=len(data)
            files['identical']+=int(path.is_file() and path.read_bytes()==data)
    assert all(d['files']==d['identical'] for d in folders.values())
    lab.write_json(OUT/'lite-preservation.json',dict(count=len(folders),snapshots=folders,untouched=True))
    print('original vector stores verified',len(folders))
def up():
    prepare()
    lab.compose('--profile','vector','up','-d','--pull','never','--wait','--wait-timeout','190','milvus',
                show=True,timeout=245)
def client(**kw):
    from pymilvus import MilvusClient
    return MilvusClient(**kw)
def setup():
    runner.check()
    assert version('pymilvus')=='3.0.4'
    root=client(uri=URI,timeout=12,user='root',password=lab.config()['MILVUS_PASSWORD'])
    build=root.get_server_version(timeout=5)
    assert '3.0.7' in build
    print('Milvus',build,flush=True)
    for env in lab.ENVS:
        runner.check()
        cfg=service(env)
        db=cfg['db_name']
        role=cfg['user']+'_role'
        if db not in root.list_databases():root.create_database(db)
        if cfg['user'] not in root.list_users():root.create_user(cfg['user'],cfg['password'])
        if role not in root.list_roles():root.create_role(role)
        for perm in ('ShowCollections','CreateCollection','DescribeDatabase','CollectionAdmin'):
            root.grant_privilege_v2(role_name=role,privilege=perm,collection_name='*',db_name=db,timeout=8)
        root.grant_role(cfg['user'],role)
    root.close()
def deny(action):
    runner.check()
    try:action()
    except Exception as e:
        reason=str(e).lower()
        if any(w in reason for w in ('permission deny','permission denied','permissiondeny','unauthenticated',
              'authentication fail','not authorized','privilege','not authenticated','authorization fail','not permitted',
              'forbidden','permissiondenied','auth check failure','auth check failed','authentication error','invalid username or password')):
            return 'denied'
        raise
    raise AssertionError('unexpected cross-environment access')
def verify():
    runner.check()
    details={}
    fixture='permissions_check_v1'
    for env in lab.ENVS:
        with contextlib.closing(client(**service(env))) as c:
            if not c.has_collection(fixture):c.create_collection(fixture,dimension=4,metric_type='COSINE')
            c.upsert(fixture,[dict(id=1,vector=[1.,0.,0.,0.],environment=env)])
            rows=c.get(fixture,ids=[1],output_fields=['environment'],consistency_level='Strong')
            assert len(rows)==1 and rows[0]['environment']==env
            details[env]=dict(database=NAME+env,ownReadWrite=True)
    def read(**kw):
        with contextlib.closing(client(**kw)) as c:
            return c.query(fixture,filter='id==1',output_fields=['environment'],timeout=5)
    for env in lab.ENVS:
        other='test' if env=='dev' else 'dev'
        details[env]['other']=deny(lambda:read(**dict(service(env),db_name=NAME+other)))
        # gRPC intentionally reports the same generic connection error on transport and
        # authentication failure. The REST endpoint gives an unambiguous 401 / 1800.
        import requests
        with requests.Session() as http:
            http.trust_env=False
            for test,headers in [('anonymous',{}),('wrongSecret',{'Authorization':'Bearer '+service(env)['user']+':invalid-test'})]:
                r=http.post(URI+'/v2/vectordb/entities/query',headers=headers,timeout=6,
                    json=dict(dbName=NAME+env,collectionName=fixture,filter='id==1'))
                assert r.status_code==401 and r.json()['code']==1800
                details[env][test]=r.status_code
        print(env,details[env],flush=True)
    images={}
    for name in ['milvus','vector-meta','vector-objects']:
        ident=lab.compose('--profile','vector','ps','-q',name).strip()
        if not ident:raise RuntimeError('Missing '+name)
        # Do not read or export container env/arguments.
        args=['{{.Image}}','{{.State.Health.Status}}','{{.HostConfig.Memory}}','{{json .NetworkSettings.Ports}}',
              '{{range .Mounts}}{{if eq .Type "volume"}}{{.Name}} {{end}}{{end}}']
        image,health,memory,ports,volume=lab.docker('inspect',ident,'--format','|'.join(args)).strip().split('|')
        assert health=='healthy'
        published={k:v for k,v in json.loads(ports).items() if v}
        assert published==({'19530/tcp':[{'HostIp':'127.0.0.1','HostPort':'29530'}]} if name=='milvus' else {})
        images[name]=dict(image=image,health=health,bytes=int(memory),ports=published,volume=volume.strip())
    lab.write_json(OUT/'standalone.json',dict(release='3.0.7',pymilvus=version('pymilvus'),roles=details,containers=images))
    print('PASS authenticated standalone and isolation',flush=True)
if __name__=='__main__':
    logging.disable(logging.CRITICAL)
    try:
        for step in sys.argv[1:]:
            runner.check()
            {'prepare':prepare,'backup':check_backup,'up':up,'roles':setup,'check':verify}[step]()
    except Exception as e:
        import traceback
        msg=str(e)
        for secret in [*lab.config().values(),*(service(v)['password'] for v in lab.ENVS if (lab.LOCAL/v/'keys/vector.key').exists())]:
            msg=msg.replace(secret,'[private]')
        print('ERROR',type(e).__name__,[(Path(x.filename).name,x.lineno) for x in traceback.extract_tb(e.__traceback__)][-9:],msg[:450])
        sys.exit(1)
