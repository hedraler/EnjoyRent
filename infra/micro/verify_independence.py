"""Verify this project's runtime identities, schema isolation and fail-closed restarts."""
import hashlib, json, socket, sys, time
from pathlib import Path
import lab, runner, elastic, migrate, releases
import psutil
from verify_identity import Client
from checkpoint import EVIDENCE

DEST = EVIDENCE.parent / '06'
UNITS = (*runner.JAVA, 'agent')


def closed(port):
    with socket.socket() as sock:
        sock.settimeout(.15)
        return sock.connect_ex(('127.0.0.1', port)) != 0


def isolation():
    result = {}
    for env in lab.ENVS:
        for service in lab.SERVICES:
            runner.check()
            schema = f'ms_{env}_{service}'
            with lab.connect(schema) as conn, conn.cursor() as cur:
                cur.execute("SELECT database(), current_user()")
                assert cur.fetchone() == (schema, schema + '@%')
                cur.execute("SELECT DISTINCT table_schema FROM information_schema.tables "
                            "WHERE table_schema NOT IN ('information_schema','performance_schema','sys')")
                assert cur.fetchall() == ((schema,),)
                denied = migrate.permissions(cur, env, service)
                assert 'ms_base' in denied and len(denied) == len(lab.DATABASE_ENVS)*len(lab.SERVICES)+2
                result[schema] = dict(visible=[schema], denied=denied)
    print('Verified least-privilege visibility and denied reads',len(result),sum(len(v['denied']) for v in result.values()))
    lab.write_json(DEST/'permissions.json', result)


def containers(env=None):
    required = lab.required_middleware(env)
    # Only inspect allowlisted fields. No process arguments or environment variables.
    ids=lab.compose('--profile','*','ps','-aq').split()
    assert ids
    fields=['{{index .Config.Labels "com.docker.compose.project"}}','{{index .Config.Labels "com.docker.compose.service"}}',
            '{{.Config.Image}}','{{.Image}}','{{.State.Status}}','{{.State.ExitCode}}',
            '{{with index .State "Health"}}{{.Status}}{{else}}none{{end}}',
            '{{.HostConfig.Memory}}','{{.HostConfig.NanoCpus}}','{{json .NetworkSettings.Ports}}',
            '{{range .Mounts}}{{if eq .Type "volume"}}{{.Name}} {{end}}{{end}}']
    lines=lab.docker('inspect','--format','|'.join(fields),*ids).splitlines()
    result={}
    for line in lines:
        project,service,image,digest,state,code,health,mem,cpu,ports,volumes=line.split('|')
        assert project==lab.PROJECT and service not in result
        if service not in required and service in (lab.VECTOR_SERVICES | {'mysql','vector-data'}):
            continue
        if service in ('mq-init','vector-data'):
            assert state=='exited' and int(code)==0
        else:
            assert state=='running' and (health=='healthy' or (service=='cache-network' and health=='none')),(service,state,health)
        published={k:v for k,v in (json.loads(ports) or {}).items() if v}
        assert all(row['HostIp']=='127.0.0.1' for lst in published.values() for row in lst)
        result[service]=dict(image=image,id=digest,state=state,exitCode=int(code),health=health,
            memoryLimitBytes=int(mem),cpuLimit=int(cpu)/10**9,ports=published,volumes=volumes.split())
    assert required <= set(result)
    return result


def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()


def runtime(env,label,destination=DEST):
    runner.check()
    assert env in lab.ENVS and label in ('cold','final','current','restart')
    assert closed(23888) and closed(23889)
    evidence=dict(environment=env,time=time.time(),units={},legacyListeners=[],containers=containers(env))
    host=psutil.virtual_memory()
    evidence['host']=dict(logicalCpu=psutil.cpu_count(),memoryBytes=host.total,availableBytes=host.available)
    if label=='cold':
        evidence['cold']=json.loads((lab.LOCAL/'cold-start.json').read_text('utf8'))
    from zipfile import ZipFile
    with ZipFile(releases.copy(env,'gateway')) as archive:
        table=archive.read('BOOT-INF/classes/routes.tsv')
    routes=[line.split('\t') for line in table.decode('utf8').splitlines() if line]
    assert {s for method,path,dest in routes for s in dest.split('|')}==set(UNITS)-{'gateway'}
    for name in runner.PORTS:
        runner.check()
        proc=runner.owned(runner.path(env,name))
        assert proc and runner.ready(env,name),name
        record=dict(pid=proc.pid,started=proc.create_time(),port=runner.port(env,name),
                    healthy=True,workingSetBytes=proc.memory_info().rss,log=f'.local/ms-261218/{env}/logs/{name}.log')
        if label=='cold':assert proc.create_time() > evidence['cold']['stopped']
        if name in runner.JAVA:
            jar=f'enjoy-{name}-1.0-SNAPSHOT.jar'
            running=lab.LOCAL/env/'runtime'/name/jar
            built=lab.ROOT/'backend'/('enjoy-'+name)/'target'/jar
            selected=releases.selected(env,name)
            sha=digest(running)
            record.update(sha256=sha,matchesBuild=built.exists() and digest(built)==sha,
                          matchesSelected=digest(selected)==sha,artifact=str(selected.relative_to(lab.ROOT)))
            assert record['matchesSelected'],name
        if name in UNITS:
            record['routes']=len(routes) if name=='gateway' else sum(name in target.split('|') for _,_,target in routes)
        evidence['units'][name]=record
    evidence['routeSha256']=hashlib.sha256(table).hexdigest()
    client=elastic.session(env)
    other='dev' if env=='test' else 'test'
    assert client.get(elastic.BASE+f'/erms-{other}-posts/_search',timeout=6).status_code==403
    counts={}
    for name in ['units','posts']:
        rsp=client.get(elastic.BASE+f'/erms-{env}-{name}/_count',timeout=8)
        rsp.raise_for_status()
        counts[name]=rsp.json()['count']
        assert counts[name]>0
    evidence['es']=dict(counts=counts,otherEnvironment=403)
    c=Client(env)
    h=c.request('agent-index','/api/agent/v1/health').json()
    runner.check_agent_mode(h, env)
    active=lab.runtime(env)
    if active:
        evidence['targets']=active.verify()
        assert h['storage']==('postgresql' if 'agent' in active.postgres else 'sqlite')
    if active and active.config['vectors'] in ('pgvector','off'):
        # No fake Agent delegation on a health probe. Readiness of the selected PG slot is
        # checked by active.verify(), independently of the short-lived callback cache.
        assert h['index']['engine']==active.config['vectors']
        if active.config['vectors']=='pgvector':
            assert h['index']['pgvectorPercent']==active.config.get('pgvectorPercent',100)
            if active.needs_milvus:
                assert h['index']['controlReady']
    else:
        assert h['index']['ready']
    evidence['agent']=dict(h['index'],vectors=h['vectors'])
    print('Confirmed running builds',env,len(evidence['units']),'services and',len(evidence['containers']),'compose units',counts)
    destination.mkdir(parents=True,exist_ok=True)
    lab.write_json(destination/f'{label}-{env}.json',evidence)
    return evidence


def restarts(env):
    assert env in lab.ENVS
    routes=dict(user='/api/me',property='/api/properties/2',promotion='/api/posts',search='/api/posts?q=杭州',
                wallet='/api/wallet',trade='/api/me/coupons',message='/api/me/business-notices',
                agent='/api/agent/v1/health',gateway='/api/me')
    c=Client(env)
    owner=c.login('demo_owner')
    credential=owner['accessToken']
    def probe(name,expected=200):
        token=None if name in ('agent','search','promotion','property') else credential
        response=c.request(name,routes[name],expected,token)
        if expected==200:
            if name=='agent':runner.check_agent_mode(response.json(), env)
            else:assert response.json()['code']==0
        return c.out[-1]
    def infrastructure(unavailable=None):
        expected=set() if unavailable not in lab.SERVICES else {unavailable}
        status='DOWN' if expected else 'UP'
        deadline=time.monotonic()+6
        while True:
            result=c.request('infra','/actuator/health/infra',None)
            info=result.json()
            assert set(info['services'])==set(lab.SERVICES)
            assert set(info['components'])=={'db','redis','cachePermit'}
            assert set(v['status'] for v in info['services'].values())<={'UP','DOWN'}
            down={k for k,v in info['services'].items() if v['status']=='DOWN'}
            if info['status']==status and down==expected:
                assert result.status_code==(503 if expected else 200)
                assert all(v=={'status':status} for v in info['components'].values())
                return dict(**c.out[-1],unavailable=sorted(down),overall=status)
            if time.monotonic()>=deadline:
                raise RuntimeError('Health report did not converge')
            time.sleep(.25)

    results=[]
    try:
        infrastructure()
        for name in ('agent','message','search','wallet','trade','property','promotion','user','gateway'):
            runner.check()
            record=runner.path(env,name)
            old=runner.owned(record)
            item=dict(service=name,oldPid=old.pid,pre=probe(name))
            other={n:runner.owned(runner.path(env,n)).pid for n in UNITS if n!=name}
            stamp=time.monotonic()
            runner.stop(record)
            try:
                assert closed(runner.port(env,name))
                item['closed']=True
                if name=='gateway':
                    item['down']={'edgeClosed':True,'publicBusinessUnavailable':True}
                    item['unrelated']={'healthy':[n for n in other if runner.ready(env,n)]}
                    assert set(item['unrelated']['healthy'])==set(other)
                else:
                    item['down']=probe(name,503)
                    item['infraDuring']=infrastructure(name)
                    item['edgeDuring']=c.request('edge','/api/health').json()['status']
                    assert item['edgeDuring']=='UP'
                    item['unrelated']=probe('agent' if name=='user' else 'user')
                    if name=='agent':item['ordinarySearch']=probe('search')
                    if name=='user':item['anonymousSearch']=probe('search')
            finally:
                runner.start(env,name)
            item['post']=probe(name)
            item['infraAfter']=infrastructure()
            item['newPid']=runner.owned(record).pid
            item['recoverMs']=round((time.monotonic()-stamp)*1000,2)
            assert all(runner.owned(runner.path(env,n)).pid==pid for n,pid in other.items())
            item['otherPidsUnchanged']=True
            results.append(item)
            lab.write_json(DEST/f'restarts-{env}.json',results)
    finally:
        runner.check()
        c.logout(owner['refreshToken'])


if __name__=='__main__':
    if sys.argv[1]=='permissions':isolation()
    elif sys.argv[1]=='restarts':restarts(sys.argv[2])
    else:runtime(sys.argv[1],sys.argv[2])
