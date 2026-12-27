"""Install or resume isolated, versioned schemas. Only the privileged local installer can create DDL.
A signed-in Desktop session is required to open the DPAPI baseline checkpoint.
"""
import base64,hashlib,json,sys,re,collections,argparse,time,socket
from concurrent.futures import ThreadPoolExecutor
from layout import *
from checkpoint import read, EVIDENCE
import pymysql

HISTORY="""CREATE TABLE IF NOT EXISTS migration_history(
         version varchar(96) CHARACTER SET ascii PRIMARY KEY, checksum varchar(64) CHARACTER SET ascii NOT NULL,
         installed_at timestamp(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3));"""

def digest(text): return hashlib.sha256(text.encode()).hexdigest()
def source_rows(snapshot, service):
    tables={}
    for logical,data in snapshot['tables'].items():
        if service not in destinations(logical):continue
        cols=data['columns']
        for name in names(logical):
            tables[name]=dict(columns=cols,rows=[],logical=logical)
        for values in data['rows']:
            row=dict(zip(cols,values,strict=True))
            if owner(logical,row)!=service:continue
            if logical=='social_notification' and not row['source_event_id']:
                row['source_event_id']='legacy_'+str(row['id'])
            tables[physical(logical,row)]['rows'].append(list(row.values()))
    return tables

def copy_files(snapshot,env):
    store=lab.LOCAL/env/'uploads'
    store.mkdir(parents=True,exist_ok=True)
    for key,sha in backup.file_hashes(snapshot['tables']):
        file=(store/key).resolve()
        if not file.is_relative_to(store.resolve()):raise RuntimeError('Upload key outside store')
        content=base64.b64decode(snapshot['uploads'][key],validate=True)
        if hashlib.sha256(content).hexdigest()!=sha:raise RuntimeError('Bad file digest')
        file.parent.mkdir(exist_ok=True,parents=True)
        if not file.exists():
            with file.open('xb') as f:f.write(content)
        if file.read_bytes()!=content:raise RuntimeError('File changed: refusing replacement')
    return len(snapshot['uploads'])

def seed(db, snapshot, service, expected, checksum):
    with db.cursor() as cur:
        cur.execute('SET SESSION foreign_key_checks=0')
        try:
            db.begin()
            columns,keys=backup.layout(cur)
            for name,data in expected.items():
                if not set(data['columns'])<=set(columns[name]):raise RuntimeError('Unmapped '+name)
                cur.execute(f'SELECT 1 FROM {name} LIMIT 1')
                if cur.fetchone():raise RuntimeError('Destination is not empty: '+name)
                if data['rows']:
                    params=','.join(['%s']*len(data['columns']))
                    cur.executemany(f"INSERT INTO {name} ({backup.quoted(data['columns'])}) VALUES({params})",data['rows'])
                if data['logical']=='social_notification':
                    cur.execute(f'INSERT INTO notification_identity(id,recipient_user_id,source_event_id) SELECT id,recipient_user_id,source_event_id FROM {name}')
            cur.execute('SET SESSION foreign_key_checks=1')
            backup.check_foreign_keys(cur)
            for name,d in expected.items():
                cur.execute(f"SELECT {backup.quoted(d['columns'])} FROM {name} ORDER BY {backup.quoted(keys[name])}")
                rows=[[backup.scalar(x) for x in r] for r in cur.fetchall()]
                if rows!=d['rows']:raise RuntimeError('Readback failed: '+name)
            cur.execute("INSERT INTO migration_history(version,checksum) VALUES('history',%s)",(checksum,))
            db.commit()
        finally:
            db.rollback()
            cur.execute('SET SESSION foreign_key_checks=1')
def permissions(cur,env,service):
    denied=[]
    schemas=lab.DATABASE_ENVS
    for name in ['ms_base',*sorted(lab.EXTRA_DATABASES),*['ms_'+e+'_'+s for s in lab.SERVICES for e in schemas if (e,s)!=(env,service)]]:
        try:cur.execute(f'SELECT 1 FROM {name}.operation_event LIMIT 1')
        except pymysql.MySQLError as exc:
            if exc.args[0] in (1044,1142):denied.append(name)
            else:raise
        else:raise RuntimeError('Unauthorised access '+name)
    return denied
def counters(ddl,snapshot):
    def sequence(m):
        table=m[1]
        logical='social_notification' if table=='notification_identity' else table
        if logical not in snapshot['next']:return m[0]
        position=snapshot['next'][logical]
        if 'AUTO_INCREMENT' not in m[0] or type(position)!=int or not 0<position<2**63:raise ValueError('Invalid next ID')
        return m[0]+f' AUTO_INCREMENT={position}'
    return re.sub(r'(?ms)^CREATE TABLE IF NOT EXISTS \x60?(\w+)\x60? \(.*?^\) ENGINE=InnoDB',sequence,ddl)
def owner_hashes(env,snapshot):
    """Rotate only known demo identities. Never infer raw identifiers for unknown owners."""
    import hmac
    from demo import demo_identity
    def rows(name):
        data=snapshot['tables'][name]
        return [dict(zip(data['columns'],r,strict=True)) for r in data['rows']]
    def maximum(key,user):
        code=('CN_ID:'+demo_identity(user)).encode()
        return hmac.new((lab.LOCAL/key/'keys/owner.key').read_bytes(),code,hashlib.sha256).hexdigest()
    profiles=rows('owner_profile')
    for row in rows('verified_owner'):
        ids=[p['user_id'] for p in profiles if p['verified_owner_id']==row['id']
            and hmac.compare_digest(maximum('base',p['user_id']),row['identity_hash'])]
        if len(ids)!=1:raise RuntimeError('Unknown synthetic identity. No digest was changed.')
        yield row,maximum(env,ids[0])

def rekey_owners(db,env,snapshot):
    with db.cursor() as cur:
        try:
            db.begin()
            total=0
            for row,new in owner_hashes(env,snapshot):
                cur.execute("SELECT identity_hash FROM verified_owner WHERE id=%s FOR UPDATE",(row['id'],))
                current=cur.fetchone()[0]
                if current==row['identity_hash']:
                    cur.execute('UPDATE verified_owner SET identity_hash=%s WHERE id=%s AND identity_hash=%s',
                                (new,row['id'],current))
                    if cur.rowcount!=1:raise RuntimeError('Identity changed during key migration')
                elif current!=new:raise RuntimeError('Unexpected owner digest')
                total+=1
            cur.execute("INSERT INTO migration_history(version,checksum) VALUES('identity-key-v1',%s)",(digest('synthetic-only-'+env),))
            db.commit()
            print('Verified owner keys rotated',env,total)
        finally:db.rollback()

def seed_authority(db,snapshot):
    """Only frozen inputs are used here. Online services never connect across schemas."""
    def rows(table):
        raw=snapshot['tables'][table]
        return [dict(zip(raw['columns'],values,strict=True)) for values in raw['rows']]
    with db.cursor() as c:
        db.begin()
        try:
            for h in rows('owner_housing_application'):
                prop=h['rental_property_id']
                if prop is None:continue
                c.execute("SELECT owner_user_id FROM rental_property WHERE id=%s",(prop,))
                if c.fetchone()!=(h['applicant_user_id'],) or h['status']!='APPROVED':
                    raise RuntimeError('Unresolved ownership')
                c.execute("INSERT INTO housing_link VALUES(%s,%s,%s,1,NOW(3))",(h['id'],prop,digest('historical:'+str(prop))))
            units={r['id']:r['property_id'] for r in rows('rental_unit')}
            for table in ('booking','lease_intent'):
                for r in rows(table):
                    until=None
                    if table=='booking':
                        if r['status'] not in ['REQUESTED','ACCEPTED','PAID','REVIEW','ARRIVED']:continue
                        purpose='BOOK'
                        if r['status']=='ARRIVED':
                            c.execute('SELECT DATE_ADD(%s,INTERVAL 7 DAY)',(r['arrived_at'],))
                            until=c.fetchone()[0]
                    else:
                        if r['status'] not in ['DRAFT','REVIEW','DISPUTED','ACTIVE']:continue
                        purpose='LEASE' if r['status']=='ACTIVE' else 'INTENT'
                    c.execute("""INSERT INTO unit_decision(operation_id,unit_id,property_id,requester,purpose,phase,revision,expires_at)
                            SELECT %s,%s,id,%s,%s,'ACTIVE',version,%s FROM rental_property WHERE id=%s""",
                            ('legacy:'+table+':'+str(r['id']),r['unit_id'],r['tenant_user_id'],purpose,until,units[r['unit_id']]))
                    if c.rowcount!=1:raise RuntimeError('Unresolved occupancy')
            c.execute("INSERT INTO migration_history(version,checksum) VALUES('authority-links-v1',%s)",(digest('links-v1'),))
            db.commit()
        finally:db.rollback()

def next_id(cur,table,expected=None):
    """Compare three server views without advancing the auto increment counter."""
    if not re.fullmatch(r'[A-Za-z0-9_]+',table):raise ValueError('Invalid table')
    cur.execute('SET SESSION information_schema_stats_expiry=0')
    attempts=[]
    for delay in (0,.05,.25,.6):
        if delay:time.sleep(delay)
        cur.execute(f'SHOW CREATE TABLE {table}')
        ddl=cur.fetchone()[1]
        if 'AUTO_INCREMENT' not in ddl:raise RuntimeError('Missing auto increment on '+table)
        m=re.search(r'\bAUTO_INCREMENT=(\d+)',ddl)
        defined=int(m[1]) if m else 1
        cur.execute('SHOW TABLE STATUS WHERE Name=%s',(table,))
        status=dict(zip((d[0] for d in cur.description),cur.fetchone(),strict=True))['Auto_increment']
        cur.execute("SELECT auto_increment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=%s",(table,))
        actual=cur.fetchone()[0]
        attempts.append([defined,status,actual])
        if actual==status==defined and (expected is None or expected==actual):
            return dict(expected=expected,actual=actual,checks=attempts)
    raise RuntimeError(f'Sequence mismatch {table}, expected {expected}, readings {attempts}')

def verify_frozen(cur,env,service,tables,snapshot):
    columns,keys=backup.layout(cur)
    checked={}
    for name,d in tables.items():
        expected=[list(r) for r in d['rows']]
        if name=='verified_owner':
            rotated={row['id']:new for row,new in owner_hashes(env,snapshot)}
            for r in expected:
                r[d['columns'].index('identity_hash')]=rotated[r[d['columns'].index('id')]]
        cur.execute(f"SELECT {backup.quoted(d['columns'])} FROM {name} ORDER BY {backup.quoted(keys[name])}")
        rows=[[backup.scalar(x) for x in r] for r in cur.fetchall()]
        if rows!=expected:raise RuntimeError('Historical readback failed: '+name)
        users={}
        for col in ('user_id','tenant_user_id','recipient_user_id','owner_user_id','sender_user_id','actor_user_id'):
            if col not in d['columns']:continue
            counts=collections.Counter(r[d['columns'].index(col)] for r in rows)
            users[col]=dict(groups=len(counts),sha256=digest(json.dumps(sorted(counts.items(),key=lambda r:str(r[0])))))
        checked[name]=dict(logical=d['logical'],rows=len(rows),sourceColumns=len(d['columns']),primary=keys[name],
                           users=users,sha256=digest(json.dumps(rows)),equal=True)
    backup.check_foreign_keys(cur)
    if service=='user':
        if backup.read_uploads(snapshot['tables'],(lab.LOCAL/env/'uploads').resolve())!=snapshot['uploads']:
            raise RuntimeError('Attachment mismatch')
    if service=='message':
        cur.execute("SELECT id,recipient_user_id,source_event_id FROM notification_identity ORDER BY id")
        identities=cur.fetchall()
        expected=sorted(tuple(r[d['columns'].index(c)] for c in ('id','recipient_user_id','source_event_id'))
                        for d in tables.values() if d['logical']=='social_notification' for r in d['rows'])
        if list(identities)!=expected:raise RuntimeError('Notification identity mismatch')
    return checked

def install(env,service,snapshot,verify=False):
    name='ms_'+env+'_'+service
    lab.provision(name)
    checksum=digest(json.dumps(snapshot,sort_keys=True)) if snapshot else 'empty'
    tables=source_rows(snapshot,service) if snapshot else {}
    if service=='user' and snapshot:copy_files(snapshot,env)
    lab.admin(HISTORY,name)
    with lab.connect(name,autocommit=True) as db,db.cursor() as cur:
        cur.execute("SELECT GET_LOCK(%s,2)",("migrate_"+name,))
        if cur.fetchone()[0]!=1:raise RuntimeError('Concurrent migration')
        cur.execute('SELECT version,checksum FROM migration_history')
        done=dict(cur.fetchall())
        if done.get('history',checksum)!=checksum:raise RuntimeError('Snapshot mismatch; refusing to mix environments')
        fresh='history' not in done
        scripts=sorted(folder(service).glob('V*.sql'))
        for path in sorted(scripts,key=lambda p: (0 if p.stem.startswith(('V001','V003__notification_ids')) else (2 if p.stem.startswith('V002') else 3),p.name)):
            ddl=path.read_text('utf8')
            if path.stem in done:
                if done[path.stem]!=digest(ddl):raise RuntimeError('Committed migration changed: '+path.name)
                continue
            if path.stem.startswith('V002') and fresh:
                seed(db,snapshot,service,tables,checksum)
            sql=counters(ddl,snapshot) if snapshot else ddl
            lab.admin(sql,name)
            cur.execute('INSERT INTO migration_history(version,checksum) VALUES (%s,%s)',(path.stem,digest(ddl)))
        if service=='user' and snapshot and 'identity-key-v1' not in done:
            rekey_owners(db,env,snapshot)
        if service=='property' and snapshot and 'authority-links-v1' not in done:
            seed_authority(db,snapshot)
        denied=permissions(cur,env,service)
        cur.execute("SELECT count(*) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE()")
        local_fk=cur.fetchone()[0]
        sequences={}
        verified={}
        if (fresh or verify) and snapshot:
            for table,value in snapshot['next'].items():
                if service in destinations(table):
                    dst=table if table!='social_notification' else 'notification_identity'
                    sequences[dst]=next_id(cur,dst,value)
            verified=verify_frozen(cur,env,service,tables,snapshot)
        print(name,'seeded' if fresh else 'resumed',len(scripts),'revisions',len(denied),'denied reads',flush=True)
        return dict(schema=name,fresh=fresh,source=checksum,denied=denied,foreignKeys=local_fk,sequences=sequences,verified=verified,
            tables={t:dict(source=v['logical'],rows=len(v['rows']),sha256=digest(json.dumps(v['rows']))) for t,v in tables.items()})

def run(env,empty=False,services=lab.SERVICES,verify=False):
    if env not in (*lab.SERVER_ENVS,'exercise_empty') or not set(services)<=set(lab.SERVICES):raise ValueError()
    if verify:
        if empty:raise ValueError('Cannot compare empty installation to frozen data')
        for port in [23888]+[dict(dev=24100,test=24200,exercise=24300,bench=24400)[env]+i for i in range(9)]:
            with socket.socket() as sock:
                sock.settimeout(.25)
                if sock.connect_ex(('127.0.0.1',port))==0:raise RuntimeError('Stop writers before historical verification')
    snapshot=None if empty else read()
    out=EVIDENCE.parent/('01' if env in lab.ENVS else '06')
    out.mkdir(parents=True,exist_ok=True)
    if snapshot:
        totals=collections.Counter()
        for s in lab.SERVICES:
            for v in source_rows(snapshot,s).values():totals[v['logical']]+=len(v['rows'])
        assert totals==collections.Counter({k:len(v['rows']) for k,v in snapshot['tables'].items()})
    with ThreadPoolExecutor(max_workers=2) as workers:
        for data in workers.map(lambda s:install(env,s,snapshot,verify),services):
            suffix='frozen' if verify else 'install' if data['fresh'] else 'resume'
            lab.write_json(out/(data['schema']+'-'+suffix+'.json'),data)
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('env',choices=(*lab.SERVER_ENVS,'exercise_empty'))
    p.add_argument('--empty',action='store_true')
    p.add_argument('--verify-frozen',action='store_true')
    p.add_argument('--services',default=','.join(lab.SERVICES))
    args=p.parse_args()
    run(args.env,args.empty,args.services.split(','),args.verify_frozen)
