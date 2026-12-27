"""Offline exercise. No DROP or overwrite of live data.
Use two distinct immutable recovery targets and rebuild schema from pinned local migrations only.
"""
from __future__ import annotations

import base64
import collections
import gzip
import hashlib
import json
import re
import socket
import sys
from datetime import datetime, timezone
from pathlib import Path

import checkpoint
import coupon_bridge
import lab
import migrate
import runner
from checkpoint import backup, protect

OUTPUT=checkpoint.EVIDENCE.parent/'06'
STORE=lab.LOCAL/'exercise/recovery'
TARGETS={'before':'exercise_copy','after':'exercise_after'}

def stopped():
    runner.check()
    for port in [23888,*range(24300,24309)]:
        with socket.socket() as sock:
            sock.settimeout(.2)
            if sock.connect_ex(('127.0.0.1',port))==0:
                raise RuntimeError('Freeze the isolated writers before capturing or restoring')
    for name in runner.JAVA:
        if runner.owned(runner.path('exercise',name)):
            raise RuntimeError('Exercise process is active')

def digest(data):
    return hashlib.sha256(json.dumps(data,separators=(',',':'),sort_keys=True).encode()).hexdigest()

def encode(v):
    if isinstance(v,bytes):
        return {'binary':base64.b64encode(v).decode('ascii')}
    return backup.scalar(v)

def decode(v):
    if isinstance(v,dict):
        if set(v)!={'binary'}:raise ValueError('Unknown field')
        return base64.b64decode(v['binary'],validate=True)
    return v

def snapshot_database(name):
    with lab.connect(name) as db,db.cursor() as cur:
        cur.execute('SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ')
        cur.execute('START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY')
        cols,keys=backup.layout(cur)
        tables={}
        sequences={}
        descriptions={}
        for table,names in cols.items():
            if not re.fullmatch(r'[a-zA-Z0-9_]+',table):raise ValueError('Unsafe identifier')
            cur.execute(f'SHOW CREATE TABLE {table}')
            ddl=cur.fetchone()[1]
            descriptions[table]=digest(re.sub(r' AUTO_INCREMENT=\d+','',ddl))
            cur.execute(f'SELECT {backup.quoted(names)} FROM {table} ORDER BY {backup.quoted(keys[table])}')
            tables[table]=dict(columns=names,keys=keys[table],rows=[[encode(v) for v in row] for row in cur.fetchall()])
            if 'AUTO_INCREMENT' in ddl:
                sequences[table]=migrate.next_id(cur,table)['actual']
        backup.check_foreign_keys(cur)
        db.rollback()
    return dict(tables=tables,next=sequences,structure=descriptions)

def index_rows(t):
    positions=[t['columns'].index(k) for k in t['keys']]
    result={digest([row[i] for i in positions]):digest(row) for row in t['rows']}
    if len(result)!=len(t['rows']):raise ValueError('Nonunique backup key')
    return result

def changes(old,new):
    before=index_rows(old)
    current=index_rows(new)
    return dict(added=len(current.keys()-before.keys()),deleted=len(before.keys()-current.keys()),
                updated=sum(current[k]!=before[k] for k in current.keys()&before.keys()))

def coupon_snapshot(dbs,env='exercise'):
    if env not in (*lab.ENVS,'exercise'):raise ValueError('Unknown capture target')
    redis=coupon_bridge.instance(env)
    t=dbs['trade']['tables']['coupon_campaign']
    rows=[dict(zip(t['columns'],v,strict=True)) for v in t['rows']]
    result={}
    for row in rows:
        if row['status'] not in ('OPEN','STOPPED'):continue
        ident=row['id']
        keys=coupon_bridge.keys(env,ident)
        raw=[redis.dump(key) for key in keys]
        if not all(raw):raise RuntimeError('Incomplete Redis gate')
        m,s,u,x=keys
        groups=redis.xinfo_groups(x)
        if len(groups)!=1 or groups[0]['name']!=b'issuers':raise RuntimeError('Unexpected consumer group')
        if groups[0]['pending'] or groups[0].get('lag',0):raise RuntimeError('Drain stream before rehearsal')
        if int(redis.get(s))!=row['remaining'] or int(redis.hget(m,'expectedStock'))!=row['remaining']:
            raise RuntimeError('Resolve coupon stock before rehearsal')
        if int(redis.hget(u,'_version'))!=row['version']:raise RuntimeError('Resolve coupon version before rehearsal')
        if raw!=[redis.dump(key) for key in keys]:raise RuntimeError('Redis state changed while reading')
        result[str(ident)]=dict(raw=[encode(v) for v in raw],ttl=[redis.pttl(k) for k in keys],
                   stock=row['remaining'],accepted=redis.xlen(x),version=row['version'],pending=groups[0]['pending'])
    return result

def read(phase):
    path=STORE/(phase+'.dpapi')
    data=json.loads(gzip.decompress(protect(path.read_bytes(),decrypt=True)))
    if data['source']!='exercise' or data['phase']!=phase or set(data['db'])!=set(lab.SERVICES):
        raise ValueError('Unexpected checkpoint')
    return data

def capture(phase):
    stopped()
    STORE.mkdir(parents=True,exist_ok=True)
    target=STORE/(phase+'.dpapi')
    dbs={service:snapshot_database('ms_exercise_'+service) for service in lab.SERVICES}
    files=backup.read_uploads(dbs['user']['tables'],(lab.LOCAL/'exercise/uploads').resolve())
    coupons=coupon_snapshot(dbs)
    data=dict(db=dbs,source='exercise',phase=phase,files=files,coupons=coupons)
    stopped()
    if target.exists():
        existing=read(phase)
        if existing!=data:raise RuntimeError('Checkpoint exists for different data. Refusing to overwrite.')
    else:
        with target.open('xb') as f:f.write(protect(gzip.compress(json.dumps(data).encode())))
    assert read(phase)==data
    changes_by_service={}
    old=read('before') if phase=='after' else None
    for service,db in dbs.items():
        src=old['db'][service] if old else None
        changes_by_service[service]={k:dict(rows=len(v['rows']),sha=digest(v),schema=db['structure'][k],
                next=db['next'].get(k),delta=changes(src['tables'][k],v) if src else None) for k,v in db['tables'].items()}
    result=dict(phase=phase,recorded=datetime.now(timezone.utc).isoformat(),sha256=hashlib.sha256(target.read_bytes()).hexdigest(),
                databases=changes_by_service,files=len(files),coupons={k:{i:n for i,n in v.items() if i!='raw'} for k,v in coupons.items()})
    OUTPUT.mkdir(parents=True,exist_ok=True)
    lab.write_json(OUTPUT/('checkpoint-'+phase+'.json'),result)
    print(phase,'verified',sum(len(db['tables']) for db in dbs.values()),'tables,',
          sum(len(t['rows']) for db in dbs.values() for t in db['tables'].values()),'rows,',len(files),'files,',len(coupons),'coupon gates')

def definitions(service,db):
    # Strictly reconstruct tables from trusted CREATE statements. Never apply SQL from a snapshot.
    t=db['tables']['migration_history']
    installed={r[t['columns'].index('version')]:r[t['columns'].index('checksum')] for r in t['rows']}
    tables={}
    guards=[]
    for path in sorted(migrate.folder(service).glob('V*.sql')):
        body=path.read_text('utf8')
        if installed.get(path.stem)!=migrate.digest(body):
            raise RuntimeError('Migrations changed since capture: '+path.stem)
        if path.stem.startswith('V002__'):
            guards.append(body)
        for match in re.finditer(r'(?ms)^CREATE TABLE IF NOT EXISTS \x60?(\w+)\x60?\s*\(.*?;',body):
            if match[1] in tables:raise ValueError('Duplicate table')
            tables[match[1]]=match[0]
    tables['migration_history']=migrate.HISTORY
    if set(tables)!=set(db['tables']):
        raise RuntimeError('Unmapped tables: '+str(set(tables)^set(db['tables'])))
    initial=['SET NAMES utf8mb4;', 'SET SESSION foreign_key_checks=0;', 'SET SESSION innodb_ft_enable_stopword=OFF;']
    for table,ddl in tables.items():
        if table in db['next']:
            pos=db['next'][table]
            if type(pos)!=int or pos<1:raise ValueError('Invalid sequence')
            ddl=ddl[:-1]+f' AUTO_INCREMENT={pos};'
        initial.append(ddl)
    return '\n'.join(initial+['SET SESSION foreign_key_checks=1;']),'\n'.join(guards)

def restore_one(target,service,payload):
    if target not in TARGETS.values():raise ValueError('Not a recovery database')
    name='ms_'+target+'_'+service
    init,guards=definitions(service,payload)
    lab.provision(name)
    lab.admin(init,name)
    actual=snapshot_database(name)
    if actual['structure']!=payload['structure']:
        raise RuntimeError('Schema mismatch: '+str([k for k,v in actual['structure'].items() if v!=payload['structure'].get(k)]))
    present=any(t['rows'] for t in actual['tables'].values())
    if present and actual!=payload:raise RuntimeError('Destination is in use, not overwriting '+name)
    if not present:
        with lab.connect(name) as db,db.cursor() as cur:
            cur.execute('SET SESSION foreign_key_checks=0')
            try:
                db.begin()
                for table,metadata in actual['tables'].items():
                    previous=payload['tables'][table]
                    if metadata['keys']!=previous['keys'] or metadata['columns']!=previous['columns']:
                        raise ValueError('Schema mismatch '+table)
                    if not previous['rows']:continue
                    cols=metadata['columns']
                    values=','.join(['%s']*len(cols))
                    cur.executemany(f"INSERT INTO {table} ({backup.quoted(cols)}) VALUES ({values})",
                                    [[decode(v) for v in row] for row in previous['rows']])
                cur.execute('SET SESSION foreign_key_checks=1')
                backup.check_foreign_keys(cur)
                for table,meta in actual['tables'].items():
                    cur.execute(f"SELECT {backup.quoted(meta['columns'])} FROM {table} ORDER BY {backup.quoted(meta['keys'])}")
                    if [[encode(v) for v in row] for row in cur.fetchall()]!=payload['tables'][table]['rows']:
                        raise RuntimeError('Row mismatch: '+table)
                db.commit()
            finally:
                db.rollback()
                cur.execute('SET SESSION foreign_key_checks=1')
    lab.admin(guards,name)
    actual=snapshot_database(name)
    if actual!=payload:raise RuntimeError('Verification failed: '+name+' '+str([k for k in actual if actual[k]!=payload[k]]))
    total=int(lab.admin("SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema=DATABASE();",name))
    assert total==guards.count('CREATE TRIGGER ')
    with lab.connect(name) as db,db.cursor() as cur:
        denied=migrate.permissions(cur,target,service)
    print('restored',name,'tables',len(actual['tables']),'triggers',total,flush=True)
    return dict(verified=True,tables=len(actual['tables']),rows=sum(len(t['rows']) for t in actual['tables'].values()),
                sequences=len(actual['next']),checkedTriggers=total,forbidden=len(denied),sha256=digest(actual),reused=present)

def restore_coupons(target,coupons):
    redis=coupon_bridge.instance('exercise')
    for ident,entry in coupons.items():
        if not ident.isdigit() or any(n!=-1 for n in entry['ttl']):raise RuntimeError('Unexpected gate or TTL')
        dest=coupon_bridge.keys(target,int(ident))
        raw=[decode(v) for v in entry['raw']]
        with redis.pipeline() as pipe:
            pipe.watch(*dest)
            if not pipe.exists(*dest):
                pipe.multi()
                for key,v in zip(dest,raw,strict=True):pipe.restore(key,0,v)
                pipe.execute()
            if raw!=[redis.dump(k) for k in dest]:raise RuntimeError('Restored coupon gate mismatch')
            if redis.xpending(dest[-1],'issuers')['pending']!=entry['pending']:raise RuntimeError('Unexpected pending')
    return len(coupons)

def restore(phase):
    stopped()
    data=read(phase)
    target=TARGETS[phase]
    from concurrent.futures import ThreadPoolExecutor
    with ThreadPoolExecutor(max_workers=2) as workers:
        details=dict(zip(lab.SERVICES,workers.map(lambda s:restore_one(target,s,data['db'][s]),lab.SERVICES),strict=True))
    files=migrate.copy_files({'tables':data['db']['user']['tables'],'uploads':data['files']},target)
    assert backup.read_uploads(data['db']['user']['tables'],(lab.LOCAL/target/'uploads').resolve())==data['files']
    coupons=restore_coupons(target,data['coupons'])
    stopped()
    report=dict(target=target,source='exercise',phase=phase,sha256=digest(data),verified=details,files=files,couponGates=coupons)
    lab.write_json(OUTPUT/('recovery-'+phase+'.json'),report)
    print(target,'full equality',sum(x['rows'] for x in details.values()),'rows',files,'files',coupons,'gates')

def activate(phase):
    if phase!='after':raise RuntimeError('Only resume on the most recent write boundary')
    stopped()
    marker=lab.LOCAL/'exercise/use-recovery.json'
    saved=json.loads((OUTPUT/'recovery-after.json').read_text('utf8'))
    if marker.exists():
        if json.loads(marker.read_text('utf8'))!=saved:raise RuntimeError('Recovery marker differs')
        return
    data=read('after')
    if saved['sha256']!=digest(data):raise RuntimeError('Bad recovery report')
    for service in lab.SERVICES:
        for env in ['exercise','exercise_after']:
            if snapshot_database('ms_'+env+'_'+service)!=data['db'][service]:
                raise RuntimeError('New changes after freeze, refusing outdated target')
    if coupon_snapshot(data['db'])!=data['coupons']:raise RuntimeError('Original Redis changed after freeze')
    restore_coupons('exercise_after',data['coupons'])
    stopped()
    lab.write_json(marker,saved)
    print('Exercise restart now uses the checked write boundary')

if __name__=='__main__':
    action,phase=sys.argv[1:]
    if phase not in TARGETS:raise ValueError('Unknown checkpoint')
    {'capture':capture,'restore':restore,'activate':activate}[action](phase)
