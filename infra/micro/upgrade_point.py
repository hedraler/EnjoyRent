"""Before an upgrade, capture only the stopped target. Never restore over a live installation."""
from __future__ import annotations

from contextlib import closing
import gzip
import hashlib
import json
import re
import secrets
import sqlite3
from datetime import datetime, timezone

import checkpoint
import cutover
import lab
import migrate
import protected_state
import runner
from verify_independence import closed

STORE=lab.LOCAL/'upgrade-points'
OUTPUT=checkpoint.EVIDENCE.parent/'06'/'upgrade-points'


def quiescent(env):
    runner.check()
    if env not in lab.ENVS:
        raise ValueError('Unknown target')
    for name in (*runner.PORTS,'demo'):
        if runner.owned(runner.path(env,name)) or not closed(runner.port(env,name)):
            raise RuntimeError('Stop all writers for '+env+' before taking a checkpoint')


def definitions(env):
    baseline=checkpoint.read()
    expected=migrate.digest(json.dumps(baseline,sort_keys=True))
    pending={}
    for service in lab.SERVICES:
        runner.check()
        scripts={p.stem:migrate.digest(p.read_text('utf8')) for p in migrate.folder(service).glob('V*.sql')}
        with lab.connect('ms_'+env+'_'+service) as db,db.cursor() as c:
            c.execute('SELECT version,checksum FROM migration_history')
            actual=dict(c.fetchall())
        if actual.get('history')!=expected:
            raise RuntimeError('Different historical snapshot for '+service)
        for revision,digest in actual.items():
            if revision.startswith('V') and scripts.get(revision)!=digest:
                raise RuntimeError('Missing or modified committed migration in '+service)
        pending[service]=sorted(scripts.keys()-actual.keys())
    return pending


def assistant(env):
    """Read current SQLite state, including any committed WAL frames, without modifying the source."""
    root=lab.LOCAL/env/'agent'
    namespace='enjoyrent-'+hashlib.sha256(runner.url(env,'gateway').encode()).hexdigest()[:12]
    result={}
    for path in [root/namespace/'assistant.sqlite3',root/'public-index/public-vectors.sqlite3']:
        runner.check()
        with closing(sqlite3.connect(path.as_uri()+'?mode=ro',uri=True)) as src, \
                closing(sqlite3.connect(':memory:')) as dest:
            src.backup(dest)
            if dest.execute('PRAGMA integrity_check').fetchall()!=[('ok',)]:
                raise RuntimeError('Invalid Agent database')
            result[path.name]=cutover.encode(dest.serialize())
    return result


def read(name):
    if not re.fullmatch(r'(dev|test)-\d{8}T\d{6}Z-[0-9a-f]{12}',name):
        raise ValueError('Unknown checkpoint ID')
    data=json.loads(gzip.decompress(checkpoint.protect((STORE/(name+'.dpapi')).read_bytes(),decrypt=True)))
    if data['id']!=name or set(data['databases'])!=set(lab.SERVICES):
        raise RuntimeError('Checkpoint scope mismatch')
    return data


def capture(env):
    quiescent(env)
    pending=definitions(env)
    from verify_balances import Audit
    audit=Audit(env).audit()
    quiescent(env)
    dbs={}
    for service in lab.SERVICES:
        runner.check()
        dbs[service]=cutover.snapshot_database('ms_'+env+'_'+service)
    files=checkpoint.backup.read_uploads(dbs['user']['tables'],(lab.LOCAL/env/'uploads').resolve())
    gates=cutover.coupon_snapshot(dbs,env)
    stores=assistant(env)
    quiescent(env)
    now=datetime.now(timezone.utc)
    name=env+'-'+now.strftime('%Y%m%dT%H%M%SZ-')+secrets.token_hex(6)
    sealed=dict(id=name,environment=env,at=now.isoformat(),databases=dbs,files=files,coupons=gates,
                assistant=stores,pending=pending)
    STORE.mkdir(exist_ok=True)
    path=STORE/(name+'.dpapi')
    with path.open('xb') as out:
        out.write(checkpoint.protect(gzip.compress(json.dumps(sealed,ensure_ascii=False).encode('utf8'))))
    runner.check()
    if read(name)!=sealed:
        raise RuntimeError('Encrypted readback mismatch. No upgrades have been applied.')
    quiescent(env)
    # Detect background writes between databases, as no cross-schema transaction is used.
    for service,db in dbs.items():
        runner.check()
        if cutover.snapshot_database('ms_'+env+'_'+service)!=db:
            raise RuntimeError('Changed source rows. Leave application stopped and inspect local writers.')
    if cutover.coupon_snapshot(dbs,env)!=gates or assistant(env)!=stores or protected_state.files_ready(env)!=len(files):
        raise RuntimeError('Changed non-SQL state. No upgrades applied.')
    quiescent(env)
    report=dict(id=name,env=env,verified=True,sha256=hashlib.sha256(path.read_bytes()).hexdigest(),pending=pending,
                files=len(files),gates=len(gates),assistantStores=len(stores),
                financialDigest=audit['personal']['sha256'],entries=audit['personal']['entries'],
                tables={k:len(v['tables']) for k,v in dbs.items()},
                rows={k:sum(len(t['rows']) for t in v['tables'].values()) for k,v in dbs.items()},
                sequences=sum(len(v['next']) for v in dbs.values()),databasesCheckedTwice=True)
    OUTPUT.mkdir(exist_ok=True,parents=True)
    lab.write_json(OUTPUT/(name+'.json'),report)
    print('Pre-upgrade checkpoint',name,sum(report['tables'].values()),'tables',sum(report['rows'].values()),
          'rows,',len(files),'files and',len(gates),'coupon gates, encrypted readback OK',flush=True)
    return report
