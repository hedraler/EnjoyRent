"""12,008 article benchmark shared with the legacy HomePostSearchHttpIT.
Use the benchmark databases only. All seeding transactions require an unused target.
"""
from __future__ import annotations
import hashlib
import time
import json
import sys
import uuid
import re
import os
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
import lab, runner, baseline, checkpoint, migrate, requests
from checkpoint import backup

TARGET=checkpoint.EVIDENCE.parent/'06'
BASE='ms_bench_legacy'
PROMO='ms_bench_promotion'
LEGACY_PORT=23889
JAVA=lab.ROOT/'backend/src/test/java/com/enjoyrent/infrastructure/cache'
SOURCE=(JAVA/'HomePostSearchHttpIT.java').read_text('utf8')
QUERIES=re.findall(r'"([^"]+)"',SOURCE.split('List<String> QUERIES = List.of(')[1].split(');')[0])[:-1]
assert len(QUERIES)==27
BULK=SOURCE.split('static void bulk(')[1].split('"""')[1].replace('?+n','%s+n')
FIX=SOURCE.split('static void fixtures(')[1].split('"""')[3]
PROMOTED=(JAVA/'HomeSearchComparison.java').read_text('utf8').split('db.update("""')[-1].split('"""')[0]
assert 'n<1000' in BULK and 'n<900' in PROMOTED and '地铁通勤日记' in FIX

def guarded():
    runner.check()
    if any(runner.owned(runner.path('bench',s)) for s in runner.JAVA) or runner.owned(runner.REGISTRY/'bench-legacy.json'):
        raise RuntimeError('Stop the isolated benchmark before seeding')

def seed_table(c,data,name):
    cols=data['columns']
    if data['rows']:
        c.executemany(f"INSERT INTO {name} ({backup.quoted(cols)}) VALUES ({','.join(['%s']*len(cols))})",data['rows'])

def load_one(name,tables):
    with lab.connect(name) as db,db.cursor() as c:
        db.begin()
        try:
            c.execute('SELECT COUNT(*) FROM app_user' if name in (BASE,'ms_bench_user') else
                      'SELECT COUNT(*) FROM rental_property' if name.endswith('_property') else 'SELECT COUNT(*) FROM community_post')
            count=c.fetchone()[0]
            if count:
                if count not in ({BASE:4,'ms_bench_user':4,'ms_bench_property':7,PROMO:12008}[name],):
                    raise RuntimeError('Occupied benchmark target')
                if name==BASE:
                    c.execute('SELECT COUNT(*) FROM community_post')
                    if c.fetchone()[0]!=12008:raise RuntimeError('Check existing fixture')
                return
            c.execute('SET SESSION foreign_key_checks=0')
            for table,src in tables.items():
                if table in ('maintenance_gate','home_rank_build') and name!=BASE:continue
                if name!=BASE and name.split('_')[-1] not in migrate.destinations(table):continue
                seed_table(c,src,table)
            if name in (BASE,PROMO):
                for batch in range(12):c.execute(BULK,(1000+batch*1000,))
                # The generated creator has id 3. Promotion, property and user obligations remain real.
                c.execute(re.sub(r'\(([1-8]),1,',r'(\1,3,',FIX))
                c.execute('SELECT count(*) FROM community_post')
                if c.fetchone()[0]!=12008:raise RuntimeError('Bad benchmark input')
            c.execute('SET SESSION foreign_key_checks=1')
            backup.check_foreign_keys(c)
            db.commit()
        finally:
            db.rollback()
            c.execute('SET SESSION foreign_key_checks=1')
        print('seeded',name,flush=True)

def fingerprint():
    result={}
    for name in (BASE,PROMO):
        with lab.connect(name) as db,db.cursor() as c:
            c.execute('SELECT id,author_user_id,title,body,photo_ids_json,status,created_at,cooperation_id FROM community_post ORDER BY id')
            articles=c.fetchall()
            result[name]=dict(count=len(articles),sha256=hashlib.sha256(json.dumps(articles,default=str).encode()).hexdigest())
    assert result[BASE]==result[PROMO]
    lab.write_json(TARGET/('posts-'+str(result[BASE]['count'])+'.json'),result)
    print(result)

def seed():
    guarded()
    lab.provision(BASE)
    if lab.admin('SELECT count(*) FROM information_schema.tables WHERE table_schema=DATABASE();',BASE)=='0':
        lab.admin(backup.target_schema({}),BASE)
        lab.admin(backup.event_definitions(),BASE)
    kept='app_user user_role user_profile file_object owner_profile verified_owner creator_profile rental_property rental_unit property_revision cooperation maintenance_gate home_rank_build'.split()
    source=checkpoint.read()
    tables={k:source['tables'][k] for k in kept}
    d=tables['cooperation']
    d['rows']=d['rows'][:3]
    d['rows'][1][d['columns'].index('expires_at')]='2025-12-31 00:00:00'
    for name in [BASE,'ms_bench_user','ms_bench_property',PROMO]:load_one(name,tables)
    migrate.copy_files(source,'bench')
    fingerprint()

def plus():
    guarded()
    for name in (BASE,PROMO):
        with lab.connect(name) as db,db.cursor() as c:
            c.execute('SELECT COUNT(*) FROM community_post')
            count=c.fetchone()[0]
            if count==12908:continue
            if count!=12008:raise RuntimeError('Unexpected benchmark dataset')
            c.execute(PROMOTED.replace('SELECT 1,CONCAT','SELECT 3,CONCAT'))
            assert c.rowcount==900
            db.commit()
    fingerprint()

def legacy(command):
    record=runner.REGISTRY/'bench-legacy.json'
    if command=='stop':
        runner.stop(record)
        return
    runner.check()
    if runner.owned(record):raise RuntimeError('Benchmark already active')
    import socket
    with socket.socket() as sock:
        if sock.connect_ex(('127.0.0.1',LEGACY_PORT))==0:raise RuntimeError('Legacy benchmark port occupied')
    env=baseline.env_base()
    for k,v in env.items():
        if 'erms-base' in v:env[k]=v.replace('erms-base','erms-benchold')
        if 'erms:base:' in v:env[k]=v.replace('erms:base:','erms:benchold:')
    env.update(lab.login(BASE))
    env.update(SERVER_PORT=str(LEGACY_PORT),REDIS_DATABASE='10',
      JWT_KEY_DIRECTORY=str(lab.LOCAL/'bench/keys'),OWNER_IDENTITY_KEY_FILE=str(lab.LOCAL/'bench/keys/owner.key'),
      FILE_STORAGE_ROOT=str(lab.LOCAL/'bench/uploads'),COUPON_WORKER_ENABLED='false',
      APP_BOOKING_JOBS_ENABLED='false',BOOKING_MQ_ENABLED='false',BOOKING_ASYNC_ACCEPT_NOTICE='false',
      PROPERTY_EVENTS_ENABLED='false',PHASE3_ENABLED='false',PHASE4_ENABLED='false',
      PROPERTY_BLOOM_ENABLED='false',BUSINESS_CACHE_MODE='DIRECT')
    jar=baseline.RESTORED/'backend/target/enjoy-rent-backend-1.0-SNAPSHOT.jar'
    assert jar.exists()
    tag='-Derms.instance=benchold-'+uuid.uuid4().hex
    cmd=['D:/JDK/jdk-21.0.9+10/bin/java.exe','-Xms64m','-Xmx360m','-XX:ActiveProcessorCount=2','-XX:+UseSerialGC',
                '-Dfile.encoding=UTF-8',tag,'-jar',str(jar)]
    child=runner.launch('bench','legacy',cmd,tag,env,lab.LOCAL/'bench',record)
    session=requests.Session()
    session.trust_env=False
    for _ in range(100):
        runner.check()
        if child.poll() is not None:raise RuntimeError('Benchmark legacy exited')
        try:
            r=session.get(f'http://127.0.0.1:{LEGACY_PORT}/api/posts',params={'q':'地铁通勤'},timeout=4)
            if r.status_code==200:
                print('Benchmark legacy ready',r.json()['data']['total'],flush=True)
                return
        except requests.RequestException:pass
        time.sleep(1)
    raise RuntimeError('Legacy not ready')

if __name__=='__main__':
    for arg in sys.argv[1:]:
        {'seed':seed,'plus':plus,'legacy':lambda:legacy('start'),'stop':lambda:legacy('stop'),'check':fingerprint}[arg]()
