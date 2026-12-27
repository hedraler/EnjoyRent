"""Compare deployment identity before Compose can create a replacement volume.
No credentials are copied to the evidence directory. There is no reset action.
"""
from __future__ import annotations

import argparse
from contextlib import closing
from datetime import datetime, timezone
import hashlib
import json
import sqlite3

import lab
import runner

SEAL = lab.LOCAL / 'deployment-identity.json'
VOLUMES = frozenset({'db','mq','elastic','vectors','vector_meta','vector_objects',
                      *('data-'+k for k in 'abc'),*('sentinel-'+k for k in 'abc')})
COMMON = ('lab.json','drill-accounts.json','compose.env','sentinel.yaml','redis.sh','milvus-user.yaml')


def volume_ids():
    runner.check()
    declared=lab.compose('--profile','*','config','--volumes').split()
    if len(declared)!=len(VOLUMES) or set(declared)!=VOLUMES:
        raise RuntimeError('Unexpected persistent volume declarations')
    names=[lab.PROJECT+'_'+name for name in sorted(VOLUMES)]
    fmt='{{.Name}}|{{.CreatedAt}}|{{index .Labels "com.docker.compose.volume"}}|{{index .Labels "com.docker.compose.project"}}|{{.Driver}}'
    actual={}
    for line in lab.docker('volume','inspect','--format',fmt,*names).splitlines():
        name,created,volume,project,driver=line.split('|')
        if (project!=lab.PROJECT or volume not in VOLUMES or not created or driver!='local'
                or name!=project+'_'+volume or name in actual):
            raise RuntimeError('Unverified volume identity')
        actual[name]=created
    if set(actual)!=set(names):
        raise RuntimeError('Restore all original volumes before restart')
    return actual


def identity_files(env):
    if env not in lab.ENVS:
        raise ValueError('Invalid server environment')
    keys=['keys/'+key for key in ('owner.key','verification.key','elastic.key','vector.key',
                                  'internal.key','gateway.key','jwt-private.pem','jwt-public.pem')]
    for service in (*runner.JAVA,'agent'):
        prefix='delegation/'+service+'/'
        if service!='agent':
            keys.extend((prefix+'jwt-private.pem',prefix+'jwt-public.pem'))
        keys.extend(prefix+'public/'+source+'.pem' for source in ('login',*runner.JAVA))
    return [env+'/'+p for p in keys]


def local_hashes(files):
    result={}
    root=lab.LOCAL.resolve()
    for item in files:
        path=root/item
        if not path.is_file() or path.resolve()!=path:
            raise RuntimeError('Missing or linked deployment file. Restore the protected configuration.')
        with path.open('rb') as handle:
            result[item]=hashlib.file_digest(handle,'sha256').hexdigest()
    return result


def local_storage(env):
    runner.check()
    root=lab.LOCAL.resolve()/env/'agent'
    namespace='enjoyrent-'+hashlib.sha256(runner.url(env,'gateway').encode()).hexdigest()[:12]
    sizes={}
    for name,path in [('assistant',root/namespace/'assistant.sqlite3'),
                      ('projection',root/'public-index/public-vectors.sqlite3')]:
        if not path.is_file() or path.resolve()!=path or path.stat().st_size<4096:
            raise RuntimeError('Restore the original '+env+' '+name+' store before starting')
        with closing(sqlite3.connect(path.as_uri()+'?mode=ro',uri=True,timeout=8)) as connection:
            if connection.execute('PRAGMA quick_check').fetchall()!=[('ok',)]:
                raise RuntimeError('SQLite integrity check failed')
            tables=connection.execute("SELECT COUNT(*) FROM sqlite_master WHERE type='table'").fetchone()[0]
            if not tables:
                raise RuntimeError('Empty local store; refusing to recreate data')
            sizes[name]=tables
    return sizes


def files_ready(env):
    import checkpoint
    runner.check()
    root=lab.LOCAL.resolve()/env/'uploads'
    if not root.is_dir() or root.resolve()!=root:
        raise RuntimeError('Missing upload store')
    with lab.audit_connection(env,'user') as db,db.cursor() as cur:
        cur.execute("SELECT storage_key,sha256 FROM file_object WHERE status='READY'")
        records=cur.fetchall()
    for key,digest in records:
        if not checkpoint.backup.FILE_KEY.fullmatch(key):
            raise RuntimeError('Unrecognized upload key')
        path=root/key
        if path.resolve()!=path or not path.is_file() or not path.is_relative_to(root):
            raise RuntimeError('Missing or linked READY upload')
        with path.open('rb') as file:
            if hashlib.file_digest(file,'sha256').hexdigest()!=digest:
                raise RuntimeError('Corrupt READY upload')
    return len(records)


def current(env=None):
    result={'project':lab.PROJECT,'volumes':volume_ids(),'common':local_hashes(COMMON),
            'keys':{},'sqlite':{}}
    for e in lab.ENVS if env is None else [env]:
        result['keys'][e]=local_hashes(identity_files(e))
        result['sqlite'][e]=local_storage(e)
    return result


def compare(saved, actual):
    for name in ('project','volumes','common'):
        if saved[name]!=actual[name]:
            raise RuntimeError('Changed '+name+'. Restore the expected protected state before starting.')
    for env in actual['keys']:
        if saved['keys'][env]!=actual['keys'][env]:
            raise RuntimeError('Inconsistent '+env+' signing or service keys')
        if any(n<saved['sqlite'][env][store] for store,n in actual['sqlite'][env].items()):
            raise RuntimeError('Unexpected local store schema regression')


def verify(env=None):
    runner.check()
    if not SEAL.is_file() or SEAL.resolve()!=SEAL:
        raise RuntimeError('Missing deployment identity. Use the original protected inventory for this installation.')
    actual=current(env)
    compare(json.loads(SEAL.read_text('utf8')),actual)
    print('Verified protected state:',len(actual['volumes']),'persistent volumes,',len(actual['keys']),
          'key sets and SQLite integrity',flush=True)
    return actual


def record():
    """Explicit one-time inventory of a healthy existing deployment, never automatic on start."""
    import checkpoint
    from verify_independence import containers
    from deploy import validate_data
    runner.check()
    if SEAL.exists():
        verify()
        return
    containers()
    state=current()
    ready={}
    for env in lab.ENVS:
        validate_data(env)
        ready[env]=files_ready(env)
    state['sealed']=datetime.now(timezone.utc).isoformat()
    runner.check()
    with SEAL.open('x',encoding='utf8') as stream:
        json.dump(state,stream,sort_keys=True)
    verify()
    out=checkpoint.EVIDENCE.parent/'06'/'deployment-identity.json'
    lab.write_json(out,dict(project=lab.PROJECT,recorded=state['sealed'],volumes=state['volumes'],
          sqliteTables=state['sqlite'],readyUploads=ready,protectedKeys={k:len(v) for k,v in state['keys'].items()},
          configurationFiles=len(state['common'])))
    print('Verified READY files',ready)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation',choices=('record','verify'))
    if not __debug__:raise RuntimeError('Enable assertions')
    if parser.parse_args().operation=='record':record()
    else:verify()
