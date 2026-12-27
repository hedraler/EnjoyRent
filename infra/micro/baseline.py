"""Run the preserved application exclusively against the local synthetic baseline."""
from __future__ import annotations
import json, os, shutil, subprocess, sys, time, urllib.request
from pathlib import Path
import lab
from lab import LOCAL, ROOT, SCRIPTS, config, connect, compose
sys.path.insert(0,str(SCRIPTS/'database'))
from demo import Demo
from common import DatabaseError

TASK=ROOT.parent/'EnjoyRent微服务改造'
RESTORED=TASK/'.local/pre-20261218/restored/enjoy-rent'
EVIDENCE=TASK/'证据/00'
PORT=23888
TOPICS=dict(BOOKING_MQ_TOPIC='booking-payment-timeout',BOOKING_NOTICE_TOPIC='booking-events',
    PROPERTY_EVENTS_TOPIC='property-events',SOCIAL_EVENTS_TOPIC='social-events',POST_EVENTS_TOPIC='post-events',
    WORKFLOW_DUE_TOPIC='workflow-due',CONVERSATION_EVENTS_TOPIC='conversation-events',WORKSPACE_EVENTS_TOPIC='workspace-events')
GROUPS='BOOKING_MQ_GROUP BOOKING_NOTICE_GROUP PROPERTY_EVENTS_GROUP APP_PHASE3_WORKFLOW_GROUP APP_PHASE3_SOCIAL_NOTIFICATIONS_GROUP APP_PHASE3_SOCIAL_INVALIDATION_GROUP APP_PHASE3_POSTS_BLOOM_GROUP APP_PHASE3_RANK_GROUP APP_PHASE4_CHAT_INBOX_GROUP APP_PHASE4_CHAT_PUSH_GROUP APP_PHASE4_OWNER_SUMMARY_GROUP APP_PHASE4_CREATOR_SUMMARY_GROUP'.split()
def topics():
    mq=('exec','-T','broker','sh','mqadmin')
    names=set(compose(*mq,'topicList','-n','namesrv:9876').split())
    mapping={'erms-base-'+name:('DELAY' if name in ('booking-payment-timeout','workflow-due') else 'NORMAL') for name in TOPICS.values()}
    for env in lab.SERVER_ENVS:
        mapping['erms-'+env+'-facts']='NORMAL'
        mapping['erms-'+env+'-due']='DELAY'
    for name,kind in mapping.items():
        if name not in names:
            log=compose(*mq,'updateTopic','-n','namesrv:9876','-b','127.0.0.1:20911','-t',name,'-a','+message.type='+kind,'-r','4','-w','4')
            if 'success' not in log: raise RuntimeError('MQ topic failed '+name)
        print('topic',name,kind,flush=True)
    after=set(compose(*mq,'topicList','-n','namesrv:9876').split())
    assert set(mapping)<=after
    out=EVIDENCE.parent/'06' if 'exercise' in lab.SERVER_ENVS else EVIDENCE
    out.mkdir(parents=True,exist_ok=True)
    lab.write_json(out/('topics-bench.json' if 'bench' in lab.SERVER_ENVS else 'topics.json'),mapping)

def env_base():
    cfg=config()
    env={k:v for k,v in os.environ.items() if k.upper() in ('COMSPEC','SYSTEMDRIVE','PATHEXT','SYSTEMROOT','TEMP','TMP','USERPROFILE','LOCALAPPDATA','PATH','APPDATA','WINDIR','PROGRAMFILES','JAVA_HOME','HOMEDRIVE','HOMEPATH')}
    env.update(SERVER_ADDRESS='127.0.0.1',SERVER_PORT=str(PORT),SPRING_PROFILES_ACTIVE='demo',
        SPRING_JMX_ENABLED='false',JWT_ISSUER='erms-base',JWT_AUDIENCE='erms-base-web',
        JWT_KEY_DIRECTORY=str(LOCAL/'base/keys'),OWNER_IDENTITY_KEY_FILE=str(LOCAL/'base/keys/owner.key'),
        FILE_STORAGE_ROOT=str(LOCAL/'base/uploads'), WS_ALLOWED_ORIGINS='http://127.0.0.1:23573,http://127.0.0.1:23574',
        REDIS_SENTINEL_MASTER='er-ms-primary',REDIS_PASSWORD=cfg['REDIS_PASSWORD'],REDIS_DATABASE='12',
        CACHE_MASTER_PERMIT_FILE=str(LOCAL/'permit.properties'),REDIS_SENTINEL_NODES=','.join(f'{h}:{p}' for h,p in lab.SENTINELS),
        ROCKETMQ_NAMESRV='127.0.0.1:19876',BUSINESS_CACHE_REDIS_PREFIX='erms:base:biz:',AUTH_REDIS_NAMESPACE='erms:base:auth',
        BUSINESS_CACHE_REPLICA_ACK_ENABLED='true',PROPERTY_EVENTS_ENABLED='true',PROPERTY_BLOOM_MODE='SHADOW',PHASE3_ENABLED='true',PHASE4_ENABLED='true',
        BOOKING_MQ_ENABLED='true',COUPON_REDIS_PREFIX='erms:base:coupon:',CHAT_REDIS_CHANNEL='erms:base:chat',
        **lab.login('ms_base'),**{key:'erms-base-'+name for key,name in TOPICS.items()},**{key:'erms-base-'+key.lower().replace('_','-') for key in GROUPS})
    return env
def start():
    jar=RESTORED/'backend/target/enjoy-rent-backend-1.0-SNAPSHOT.jar'
    assert jar.is_file()
    java=Path(os.getenv('JAVA_HOME','D:/JDK/jdk-21.0.9+10'))/'bin/java.exe'
    if not java.exists() or '21' not in str(java): java=Path('D:/JDK/jdk-21.0.9+10/bin/java.exe')
    with (LOCAL/'base/java.log').open('ab') as log:
        cmd=[str(java),'-Xms96m','-Xmx390m','-XX:ActiveProcessorCount=3','-XX:+UseSerialGC','-Dfile.encoding=UTF-8','-Derms.instance=base-261218','-jar',str(jar)]
        child=subprocess.Popen(cmd,cwd=LOCAL/'base',env=env_base(),stdout=log,stderr=log,stdin=subprocess.DEVNULL,creationflags=subprocess.CREATE_NO_WINDOW)
        lab.write_json(LOCAL/'base/pid.json',{'pid':child.pid,'jar':str(jar)})
    for _ in range(110):
        if child.poll() is not None: raise RuntimeError('Baseline exited, inspect protected log.')
        try:
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open('http://127.0.0.1:23888/actuator/health/infra',timeout=3) as res:
                if json.load(res)['status']=='UP': break
        except OSError: pass
        time.sleep(1)
    else: raise RuntimeError('Baseline did not become ready')
    print('Baseline UP',PORT,child.pid,flush=True)
def seed():
    with connect('ms_base',autocommit=True) as db:
        demo=Demo(db,config(),PORT)
        if demo.row("SELECT 1 FROM operation_event WHERE subject_type='DEMO_SEED_V1' AND action='COMPLETE'"): return
        try:
            demo.fill()
            with db.cursor() as cur:
                cur.execute("INSERT INTO operation_event(actor_kind,subject_type,subject_id,action,detail) VALUES('SYSTEM','DEMO_SEED_V1',1,'COMPLETE','Synthetic HTTP baseline')")
        finally:
            for who in list(demo.sessions):
                try: demo.logout(who)
                except (OSError,DatabaseError): print('Logout not confirmed')
if __name__=='__main__':
    for arg in sys.argv[1:]: {'topics':topics,'start':start,'seed':seed}[arg]()
