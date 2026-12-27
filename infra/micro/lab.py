"""Local development utilities. No legacy databases, cloud SDKs or external host targets."""
from __future__ import annotations
import importlib.util
import json
import os
import re
import secrets
import subprocess
import sys
import time
from pathlib import Path
from cryptography.hazmat.primitives import serialization as pem
from cryptography.hazmat.primitives.asymmetric import rsa
import pymysql
HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
LOCAL = ROOT / '.local/ms-261218'
AGENT = ROOT.parent/'rent-agent'
sys.path.insert(0,str(LOCAL/'python'))
SCRIPTS = HERE.parent/'scripts'
PROJECT = 'er-ms-261218'
MYSQL_PORT = 23306
SENTINELS = [("127.0.0.1",i) for i in range(28379,28382)]
SERVICES = ('user','property','promotion','trade','wallet','message','search')
ENVS = ('dev','test')
# The cutover lab never holds an Agent provider key. Extra schemas are offline restore targets.
SERVER_ENVS = (*ENVS,'exercise','bench')
DATABASE_ENVS = (*SERVER_ENVS,'exercise_empty','exercise_copy','exercise_after')
EXTRA_DATABASES={'ms_bench_legacy','ms_bench_shards'}
def extra_accounts():
    return EXTRA_DATABASES|{'ms_'+e+'_'+s for s in SERVICES for e in DATABASE_ENVS if e not in ENVS}
def write_json(path, data):
    temp = path.with_suffix('.tmp-'+secrets.token_hex(5))
    temp.write_text(json.dumps(data, ensure_ascii=False, indent=2),encoding='utf8')
    temp.replace(path)
def keys(directory):
    directory.mkdir(parents=True, exist_ok=True)
    private=directory/'jwt-private.pem'
    public=directory/'jwt-public.pem'
    if private.exists() or public.exists():
        if not private.exists() or not public.exists(): raise RuntimeError('Incomplete RSA pair')
        return
    pair=rsa.generate_private_key(public_exponent=65537,key_size=3072)
    with private.open('xb') as f: f.write(pair.private_bytes(pem.Encoding.PEM,pem.PrivateFormat.PKCS8,pem.NoEncryption()))
    with public.open('xb') as f: f.write(pair.public_key().public_bytes(pem.Encoding.PEM,pem.PublicFormat.SubjectPublicKeyInfo))
def init():
    LOCAL.mkdir(parents=True,exist_ok=True)
    secret=LOCAL/'lab.json'
    if not secret.exists():
        cfg={k:secrets.token_hex(20) for k in ['MS_ROOT_PASSWORD','REDIS_PASSWORD','DEMO_PASSWORD','ES_PASSWORD','MILVUS_PASSWORD','MINIO_PASSWORD','MAIL_PASSWORD','base',*['ms_'+e+'_'+s for s in SERVICES for e in ENVS]]}
        with secret.open('x',encoding='utf8') as f: json.dump(cfg,f,indent=2)
    extra=LOCAL/'drill-accounts.json'
    if not extra.exists():
        with extra.open('x',encoding='utf8') as f:
            json.dump({'ms_'+e+'_'+s:secrets.token_hex(20) for s in SERVICES
                       for e in DATABASE_ENVS if e not in ENVS},f)
    drill_accounts=json.loads(extra.read_text('utf8'))
    new={name:secrets.token_hex(20) for name in extra_accounts() if name not in drill_accounts}
    if new:write_json(extra,{**drill_accounts,**new})
    for env in ('base',*SERVER_ENVS):
        directory=LOCAL/env
        keys(directory/'keys')
        owner=directory/'keys/owner.key'
        if not owner.exists():
            with owner.open('xb') as f: f.write(secrets.token_bytes(32))
        if env!='base':
            for service in ('gateway',*SERVICES):
                keys(directory/'delegation'/service)
            for service in ('gateway',*SERVICES,'agent'):
                public=directory/'delegation'/service/'public'
                public.mkdir(parents=True,exist_ok=True)
                for source in ('login','gateway',*SERVICES):
                    origin=directory/'keys' if source=='login' else directory/'delegation'/source
                    key=(origin/'jwt-public.pem').read_bytes()
                    target=public/(source+'.pem')
                    if not target.exists():
                        with target.open('xb') as f: f.write(key)
                    if target.read_bytes()!=key: raise RuntimeError('Public authority mismatch')
            for k in ('verification','internal','gateway'):
                path=directory/'keys'/(k+'.key')
                if not path.exists():
                    with path.open('x') as f: f.write(secrets.token_hex(32))
    # Keep the repository's Redis HA topology, materialize it under unique ports.
    for src,target in [('compose.redis-sentinel.yml','sentinel.yaml'),('redis-sentinel/launch.sh','redis.sh')]:
        text=(HERE.parent/src).read_text('utf8')
        text=text.replace('./redis-sentinel/launch.sh','../../.local/ms-261218/redis.sh').replace('unless-stopped','"no"')
        for p in (17379,17380,17381,27379,27380,27381): text=text.replace(str(p),str(p+1000))
        (LOCAL/target).write_text(text,encoding='utf8',newline='\n')
    return config()
def config():
    data=json.loads((LOCAL/'lab.json').read_text('utf8'))
    added=LOCAL/'drill-accounts.json'
    if added.exists():
        extra=json.loads(added.read_text('utf8'))
        if set(extra)!=extra_accounts():
            raise RuntimeError("Unknown rehearsal account")
        data.update(extra)
    return data
def docker(*args,data=None,timeout=240,show=False):
    subenv={k:v for k,v in os.environ.items() if not k.startswith(('DOCKER_','COMPOSE_','REDIS_','MYSQL_','RENT_','DASHSCOPE_','MS_'))}
    cmd=['docker','--context','desktop-linux']
    if subprocess.check_output(cmd+['context','inspect','desktop-linux','--format','{{.Endpoints.docker.Host}}'],env=subenv).strip()!=b'npipe:////./pipe/dockerDesktopLinuxEngine':
        raise RuntimeError('Expected Docker Desktop Linux pipe')
    cfg=config()
    subenv.update({k:cfg[k] for k in ('MS_ROOT_PASSWORD','REDIS_PASSWORD','ES_PASSWORD','MINIO_PASSWORD','MILVUS_PASSWORD')})
    subenv.update(REDIS_MAXMEMORY='96mb',REDIS_SENTINEL_MASTER='er-ms-primary',REDIS_AOF_FSYNC='always')
    proc=subprocess.run(cmd+list(args),input=data.encode('utf8') if data is not None else None,env=subenv,
        cwd=HERE,timeout=timeout,capture_output=True)
    if proc.returncode or show:
        output=(proc.stderr+proc.stdout).decode('utf8',errors='replace')
        for secret in cfg.values(): output=output.replace(secret,'[hidden]')
        print(output[-3000:])
    if proc.returncode: raise RuntimeError(f'Docker operation failed ({proc.returncode})')
    return proc.stdout.decode('utf8')
def compose(*args,**kw):
    return docker('compose','--project-name',PROJECT,'--env-file',str(LOCAL/'compose.env'),'-f',str(HERE/'compose.yaml'),'-f',str(LOCAL/'sentinel.yaml'),*args,**kw)
def grant():
    spec=importlib.util.spec_from_file_location('topology',SCRIPTS/'Test-SentinelTopology.py')
    module=importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    path=LOCAL/'permit.properties'
    fn=module.restore_after_restart if path.exists() else module.write_grant
    fn(SENTINELS,path,'er-ms-primary',config()['REDIS_PASSWORD'])
    print('Redis primary and majority grant verified')
def up():
    init()
    (LOCAL/'compose.env').touch(exist_ok=True)
    compose('up','-d','--wait','--wait-timeout','140',show=True)
    grant()
def admin(sql,database=None):
    if database and not re.fullmatch(r'ms_(base|(?:test|dev|exercise|bench)_[a-z0-9_]+)',database): raise ValueError('Not a lab database')
    command=['exec','-T','mysql','sh','-c','MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --protocol=socket -uroot --default-character-set=utf8mb4 -N -B "$@"','lab']
    if database: command.append(database)
    return compose(*command,data=sql,timeout=300).strip()
def runtime(env):
    """Pinned dev/test routing is separate from the original protected deployment secrets."""
    if env not in ENVS:
        return None
    import pg_runtime
    return pg_runtime.load(env)


VECTOR_SERVICES = frozenset({"milvus", "vector-meta", "vector-objects"})


def required_middleware(env=None):
    """Original Compose units used by this environment. Never stop a sibling's dependencies."""
    active = runtime(env)
    required = {"elastic", "broker", "namesrv", "cache-network", *("cache-"+k for k in "abc"),
                *("observer-"+k for k in "abc")}
    if not active or not set(SERVICES).issubset(active.postgres):
        required.add("mysql")
    if not active or active.needs_milvus:
        required.update(VECTOR_SERVICES)
    return required


def audit_connection(env, service):
    if service not in SERVICES:
        raise ValueError("Unknown service")
    active = runtime(env)
    if active and service in active.postgres:
        return active.connect(service)
    return connect('ms_'+env+'_'+service)


def login(name):
    if name!='ms_base' and name not in EXTRA_DATABASES and name not in ['ms_'+e+'_'+s for e in DATABASE_ENVS for s in SERVICES]: raise ValueError('Unknown schema')
    return dict(MYSQL_PORT=str(MYSQL_PORT),MYSQL_USER=name,MYSQL_PASSWORD=config()['base' if name=='ms_base' else name],MYSQL_DATABASE=name)
def connect(name,**options):
    cfg=login(name)
    return pymysql.connect(host='127.0.0.1',port=MYSQL_PORT,user=cfg['MYSQL_USER'],password=cfg['MYSQL_PASSWORD'],
        database=name,charset='utf8mb4',init_command="SET time_zone='+00:00'",connect_timeout=5,read_timeout=120,**options)
def provision(name):
    cfg=login(name)
    escaped=name.replace('_',r'\_')
    admin(f"""CREATE DATABASE IF NOT EXISTS {name} DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
    CREATE USER IF NOT EXISTS '{name}'@'%' IDENTIFIED BY '{cfg["MYSQL_PASSWORD"]}';
    GRANT SELECT, INSERT, UPDATE, DELETE ON `{escaped}`.* TO '{name}'@'%';""")
    with connect(name) as db,db.cursor() as cur:
        cur.execute('SELECT @@server_uuid, DATABASE(), CURRENT_USER()')
        identity,schema,user=cur.fetchone()
        if schema!=name or identity!=admin('SELECT @@server_uuid;') or user!=name+'@%': raise RuntimeError('Target mismatch')
def base_db():
    sys.path.insert(0,str(SCRIPTS/'database'))
    import schema
    provision('ms_base')
    if admin('SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE();','ms_base')=='0':
        admin(schema.source(),'ms_base')
    counts=admin("""SELECT (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE'),
        (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE()),
        (SELECT COUNT(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE()),
        (SELECT COUNT(*) FROM information_schema.views WHERE table_schema=DATABASE());""",'ms_base')
    assert counts=='73\t19\t137\t1',counts
    print('ms_base:',counts)
    schema.seed_users(dict(**login('ms_base'),DEMO_PASSWORD=config()['DEMO_PASSWORD']),False)
if __name__=='__main__':
    {'init':init,'up':up,'grant':grant,'base-db':base_db,'ps':lambda:compose('ps',show=True),'stop':lambda:compose('stop',show=True)}[sys.argv[1]]()
