"""Only control this deployment. Require PID, process creation time, executable and instance tag."""
from __future__ import annotations
import lab
import releases
import psutil
import json,os,sys,time,subprocess,shutil,requests,socket,uuid
from pathlib import Path
from lab import LOCAL,HERE,ROOT,AGENT

JAVA=('gateway',*lab.SERVICES)
PORTS={s:i for i,s in enumerate((*JAVA,'agent'))}
PORTS.update(mailbox=20,web=31,admin=32)
REGISTRY=LOCAL/'processes'
REGISTRY.mkdir(parents=True,exist_ok=True)
def port(env,name):return {'dev':24100,'test':24200,'exercise':24300,'bench':24400}[env]+(9 if name=='demo' else PORTS[name])
def url(env,name):return 'http://127.0.0.1:'+str(port(env,name))
def check():
    """Release verifiers depend on Python assertions, even when run as separate scripts."""
    if not __debug__:
        raise RuntimeError('Run release checks with assertions enabled')


def check_agent_mode(health, env):
    profile = lab.runtime(env)
    expected = profile.model_access if profile else 'offline'
    if (health.get('mode') != 'enjoyrent' or health.get('parser') != 'local'
            or health.get('index', {}).get('environment') != env or health.get('vectors') != expected
            or health['index'].get('rerank') != ('qwen3-rerank' if expected == 'cloud' else 'off')):
        raise RuntimeError('Running Agent does not match the selected model settings')


def path(env,name):
    if env not in lab.SERVER_ENVS or name not in (*PORTS,'demo'):raise ValueError('Invalid service')
    return REGISTRY/f'{env}-{name}.json'
def owned(record):
    if not record.is_file():return None
    data=json.loads(record.read_text('utf8'))
    try:
        proc=psutil.Process(data['pid'])
        if proc.create_time()!=data['time']:return None
        if Path(proc.exe()).resolve()!=Path(data['exe']).resolve() or data['tag'] not in proc.cmdline():
            raise RuntimeError('Process ownership mismatch, not touching pid='+str(proc.pid))
        return proc
    except psutil.NoSuchProcess:return None
def stop(record):
    proc=owned(record)
    if proc is None:return
    children=proc.children(recursive=True)
    for p in [proc,*children]:
        try:p.terminate()
        except psutil.NoSuchProcess:pass
    _,alive=psutil.wait_procs([proc,*children],timeout=6)
    if alive:raise RuntimeError('Stop incomplete: '+record.name)
    print('stopped',record.stem,flush=True)
def jdk21():
    for home in (os.environ.get('ENJOY_JAVA_HOME'),os.environ.get('JAVA_HOME'),'D:/JDK/jdk-21.0.9+10'):
        if not home: continue
        path=Path(home).resolve()
        if not all((path/f).is_file() for f in ('bin/java.exe','bin/javac.exe','release')): continue
        if any(line.startswith(('JAVA_VERSION="21.','JAVA_VERSION="21"')) for line in (path/'release').read_text('utf8').splitlines()):
            return path
    raise RuntimeError('JDK 21 is required. Set ENJOY_JAVA_HOME to a JDK 21 folder.')


def clean_env():
    safe='COMSPEC SYSTEMDRIVE PATHEXT SYSTEMROOT TEMP TMP USERPROFILE LOCALAPPDATA PATH APPDATA WINDIR PROGRAMFILES HOMEDRIVE HOMEPATH'.split()
    return {k:v for k,v in os.environ.items() if k.upper() in safe}
def launch(env,name,cmd,tag,variables,cwd,record):
    logdir=LOCAL/env/'logs'
    logdir.mkdir(exist_ok=True,parents=True)
    with (logdir/(name+'.log')).open('ab') as log:
        proc=subprocess.Popen(cmd,cwd=cwd,env=variables,stdout=log,stderr=log,stdin=subprocess.DEVNULL,
                              creationflags=subprocess.CREATE_NO_WINDOW)
    ps=psutil.Process(proc.pid)
    info={'pid':proc.pid,'exe':ps.exe(),'time':ps.create_time(),'tag':tag}
    if name in (*JAVA,'agent'):
        info['targets']=variables.get('ER_RELEASE_TARGETS','legacy')
    if name=='user':
        info['mail']='local' if variables['SMTP_TLS_MODE']=='LOCAL' else 'smtp'
    lab.write_json(record,info)
    return proc
def restored(env):
    return env=='exercise' and (LOCAL/'exercise/use-recovery.json').is_file()

def recovery_variables(name,variables):
    # The same exercise identity and broker offsets resume against the verified new copy only.
    target='exercise_after'
    schema='ms_'+target+'_'+name
    record=json.loads((LOCAL/'exercise/use-recovery.json').read_text('utf8'))
    if record.get('target')!=target or record.get('verified',{}).get(name,{}).get('verified') is not True:
        raise RuntimeError('Not a verified rehearsal destination')
    pattern=(ROOT/'backend/enjoy-platform/src/main/resources/platform.properties').read_text('utf8')
    jdbc=next(s.split('=',1)[1] for s in pattern.splitlines() if s.startswith('spring.datasource.url='))
    jdbc=jdbc.replace('${MS_ENV}',target).replace('${ms.service}',name)
    if not jdbc.startswith('jdbc:mysql://127.0.0.1:23306/'+schema+'?'):raise RuntimeError('Not a lab datasource')
    variables.update(SPRING_DATASOURCE_URL=jdbc,SPRING_DATASOURCE_USERNAME=schema,
                     MS_DB_PASSWORD=lab.login(schema)['MYSQL_PASSWORD'],
                     APP_AUTH_REDISNAMESPACE='erms:'+target+':auth',APP_BUSINESSCACHE_REDISPREFIX='erms:'+target+':'+name+':biz:')
    if name=='trade':variables.update(APP_COUPONS_REDISPREFIX='erms:'+target+':coupon:v2:')
    if name=='user':variables.update(FILE_STORAGE_ROOT=str(LOCAL/target/'uploads'))

def uvicorn(env,name,tag,variables):
    return [str(AGENT/'.venv/Scripts/python.exe'),'-B','-X','utf8','-X',tag,'-m','uvicorn','backend.app:app',
        '--host','127.0.0.1','--port',str(port(env,name)),'--no-access-log','--no-proxy-headers'],tag,variables,AGENT

def apply_targets(env,name,variables):
    profile=lab.runtime(env)
    if profile:
        profile.runtime(name,variables)
        variables['ER_RELEASE_TARGETS']=profile.signature


def info(env,name):
    folder=LOCAL/env
    cfg=lab.config()
    if name in JAVA:
        java=jdk21()/'bin/java.exe'
    variables=clean_env()
    tag='erms-'+env+'-'+name+'-'+uuid.uuid4().hex
    if name in JAVA:
        tag='-Derms.instance='+tag
        artifact=f'enjoy-{name}'
        jar=releases.selected(env,name)
        if not jar.exists():raise RuntimeError('Build '+artifact+' first')
        # A running jar must not lock the re-build path on Windows.
        runtime=folder/'runtime'/name
        runtime.mkdir(exist_ok=True,parents=True)
        copy=runtime/releases.filename(name)
        shutil.copyfile(jar,copy)
        variables.update(MS_ENV=env,MS_KEY_DIR=str(folder/'delegation'/name),SERVER_PORT=str(port(env,name)),
            SPRING_JMX_ENABLED='false',SPRING_MAIN_BANNER_MODE='off',SERVER_FORWARD_HEADERS_STRATEGY='NONE')
        if name!='gateway':
            variables.update(MS_DB_PASSWORD=cfg['ms_'+env+'_'+name],REDIS_PASSWORD=cfg['REDIS_PASSWORD'],
                  CACHE_MASTER_PERMIT_FILE=str(LOCAL/'permit.properties'),REDIS_DATABASE={'dev':'13','test':'14','exercise':'15','bench':'11'}[env])
        if name in ('trade','wallet'):
            variables.update(SPRING_PROFILES_ACTIVE='demo')
        if name=='trade':
            (folder/'drill').mkdir(exist_ok=True)
            variables.update(MS_DRILL_DIR=str(folder/'drill'))
        if name=='search':
            variables.update(MS_ELASTIC_PASSWORD=(folder/'keys/elastic.key').read_text('ascii'),
                             MS_SEARCH_PAUSEFILE=str(folder/'search.paused'))
        if name=='message':
            variables.update(WS_ALLOWED_ORIGINS=','.join(url(env,s) for s in ('web','admin','gateway')))
        if name=='user':
            variables.update(JWT_KEY_DIRECTORY=str(folder/'keys'),FILE_STORAGE_ROOT=str(folder/'uploads'),
                OWNER_IDENTITY_KEY_FILE=str(folder/'keys/owner.key'))
            import mail_settings
            mode = os.getenv('ER_MS_MAIL_MODE','local').lower()
            variables.update(mail_settings.for_user(env,folder,port(env,'mailbox'),mode))
        if name!='gateway' and restored(env):recovery_variables(name,variables)
        apply_targets(env,name,variables)
        cmd=[str(java),'-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-Xms32m','-Xmx144m','-Xss512k',
            '-XX:ReservedCodeCacheSize=64m','-XX:CICompilerCount=2','-XX:MaxDirectMemorySize=64m',
            '-Dio.netty.allocator.numDirectArenas=2','-Dfile.encoding=UTF-8',tag,'-jar',str(copy)]
        return cmd,tag,variables,runtime
    if name=='demo':
        if env not in lab.ENVS:raise ValueError('No demo in a migration exercise')
        instance=folder/'standalone-demo'
        instance.mkdir(parents=True,exist_ok=True)
        variables.update(RENT_SOURCE='demo',RENT_RUNTIME=str(instance),RENT_MCP='stdio',
            RENT_ENV=env,
            RENT_PARSER='local',RENT_VECTORS='offline',RENT_MILVUS='0',RENT_AMAP_ACTIVE='0',
            RENT_LANGFUSE='0',PYTHON_DOTENV_DISABLED='1',PYTHONIOENCODING='utf-8',OMP_NUM_THREADS='1')
        return uvicorn(env,name,tag,variables)
    if name=='agent':
        if env not in lab.ENVS:raise ValueError('Agent is not used in the Java-only migration rehearsal')
        variables.update(RENT_SOURCE='enjoyrent',ENJOY_RENT_URL=url(env,'gateway'),
            RENT_ENV=env,MS_KEY_DIR=str(folder/'delegation/agent'),RENT_RUNTIME=str(folder/'agent'),
            RENT_PARSER='local',RENT_VECTORS='offline',RENT_RERANK='0',RENT_LANGFUSE='0',
            RENT_AMAP_ACTIVE='0',RENT_MILVUS='1',RENT_MILVUS_URI='http://127.0.0.1:29530',
            RENT_MILVUS_DB='erms_'+env,RENT_MILVUS_USER='erms_'+env+'_index',
            RENT_MILVUS_PASSWORD_FILE=str(folder/'keys/vector.key'),RENT_INDEX_DIR=str(folder/'agent/public-index'),
            PYTHON_DOTENV_DISABLED='1',
            PYTHONIOENCODING='utf-8',OMP_NUM_THREADS='1',OPENBLAS_NUM_THREADS='1')
        apply_targets(env,name,variables)
        if variables['RENT_VECTORS']=='cloud':
            variables['RENT_MODEL_SECRET']=str(AGENT/'.env')
            if variables.get("RENT_PLATFORM_VECTORS") == "milvus":
                variables['RENT_REPLAY_CAPTURE'] = str(folder/'agent/replay')
        return uvicorn(env,name,tag,variables)
    if name in ('web','admin'):
        app=ROOT/('frontend-user' if name=='web' else 'frontend-admin')
        variables.update(ENJOY_BACKEND_PORT=str(port(env,'gateway')),ENJOY_LAB_INSTANCE=tag)
        # The Vite CLI accepts a unique --mode, allowing positive ownership checks.
        return [shutil.which('node'),str(app/'node_modules/vite/bin/vite.js'),'--mode',tag,
            '--host','127.0.0.1','--strictPort','--port',str(port(env,name))],tag,variables,app
    if name=='mailbox':
        return [sys.executable,'-X','utf8','-B',str(HERE/'mailbox.py'),env,tag],tag,variables,folder
    raise ValueError(name)
def ready(env,name):
    try:
        if name=='mailbox':
            with socket.create_connection(('127.0.0.1',port(env,name)+1),timeout=2):return True
        session=requests.Session()
        session.trust_env=False
        route='/actuator/health' if name in JAVA else '/api/agent/v1/health' if name in ('demo','agent') else '/'
        r=session.get(url(env,name)+route,timeout=3)
        return r.ok and (name not in JAVA or r.json()['status']=='UP')
    except (OSError,ValueError,KeyError,requests.RequestException):return False
def start(env,name):
    check()
    record=path(env,name)
    running=owned(record)
    if running and name in (*JAVA,'agent'):
        profile=lab.runtime(env)
        selected=profile.signature if profile else 'legacy'
        if json.loads(record.read_text('utf8')).get('targets','legacy')!=selected:
            raise RuntimeError('Service targets changed. Restart the managed environment.')
    if running and name=='user':
        current=json.loads(record.read_text('utf8')).get('mail','local')
        if current!=os.getenv('ER_MS_MAIL_MODE','local').lower():
            raise RuntimeError('Mail mode changed. Restart the managed user service to apply it.')
    if not running:
        with socket.socket() as s:
            if s.connect_ex(('127.0.0.1',port(env,name)))==0:raise RuntimeError('Port occupied: '+name)
        launch(env,name,*info(env,name),record)
    for _ in range(140):
        check()
        proc=owned(record)
        if not proc:break
        if ready(env,name):
            print(env,name,'UP',proc.pid,port(env,name),flush=True)
            return
        time.sleep(.55)
    raise RuntimeError(f'{env}-{name} did not start. Check the protected log')
def main(argv):
    command=argv[0]
    env=argv[1]
    names=argv[2:] or (list(JAVA)+['mailbox'] if env not in lab.ENVS else list(PORTS))
    if command=='stop' and len(argv)==2 and env in lab.ENVS:names.append('demo')
    if command!='stop':check()
    for name in names:
        record=path(env,name)
        if command in ('stop','restart'):stop(record)
        if command in ('start','restart'):start(env,name)
        if command=='status':
            proc=owned(record)
            print(env,name,proc.pid if proc else '-', 'UP' if proc and ready(env,name) else 'DOWN')
if __name__=='__main__':
    sys.exit(main(sys.argv[1:]))
