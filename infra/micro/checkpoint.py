"""Consistent, encrypted checkpoints for the isolated ms_base. Never accepts arbitrary SQL or credentials."""
from __future__ import annotations
import gzip, hashlib, json, secrets, sys, socket, time, shutil, re
from datetime import datetime,timezone
from pathlib import Path
import pymysql
import lab
sys.path.insert(0,str(lab.SCRIPTS/'database'))
import backup
from common import grant_name
from protection import protect
from verification import verify_data
ARCHIVE=lab.LOCAL/'base/frozen.json.gz.dpapi'
EVIDENCE=lab.ROOT.parent/'EnjoyRent微服务改造/证据/00'
def freeze():
    if ARCHIVE.exists(): raise RuntimeError("A frozen baseline already exists. Use verify.")
    with socket.socket() as s:
        s.settimeout(2)
        if s.connect_ex(('127.0.0.1',23888))==0: raise RuntimeError('Stop the isolated writer first.')
    with lab.connect('ms_base') as db,db.cursor() as cur:
        cur.execute('SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ')
        cur.execute('SET SESSION information_schema_stats_expiry=0')
        cur.execute('START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY')
        tables=backup.read_tables(cur)
        cur.execute("SELECT table_name,auto_increment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND auto_increment IS NOT NULL")
        seq=dict(cur.fetchall())
        backup.check_foreign_keys(cur)
        db.rollback()
    assert len(tables)==73 and len(seq)==37
    obj={'format':backup.FORMAT,'database':'ms_base','created':datetime.now(timezone.utc).isoformat(),
        'schema':backup.schema_digest(),'tables':tables,'next':seq,'uploads':backup.read_uploads(tables,(lab.LOCAL/'base/uploads').resolve())}
    with ARCHIVE.open('xb') as f: f.write(protect(gzip.compress(json.dumps(obj).encode())))
    assert read()==obj
    print('Consistent checkpoint',backup.summary(obj))
def read():
    data=json.loads(gzip.decompress(protect(ARCHIVE.read_bytes(),decrypt=True)))
    if data['database']!='ms_base' or data['schema']!=backup.schema_digest(): raise RuntimeError('Wrong snapshot')
    return data
def verify():
    obj=read()
    with lab.connect('ms_base') as db,db.cursor() as cur:
        cur.execute('START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY')
        if backup.read_tables(cur)!=obj['tables']: raise RuntimeError('New writes since freeze')
        assert backup.read_uploads(obj['tables'],(lab.LOCAL/'base/uploads').resolve())==obj['uploads']
    print('No changes since freeze',backup.summary(obj))
def restore():
    obj=read()
    name='ms_exercise_restore_'+secrets.token_hex(5)
    user='loader_'+secrets.token_hex(7)
    passwd=secrets.token_hex(22)
    assert re.fullmatch('ms_exercise_restore_[a-f0-9]{10}',name)
    lab.admin(f"CREATE DATABASE {name} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;")
    lab.admin(backup.target_schema(obj['next']),name)
    lab.admin(f"CREATE USER '{user}'@'%' IDENTIFIED BY '{passwd}';")
    try:
        lab.admin(f"GRANT SELECT,INSERT,UPDATE ON {chr(96)}{grant_name(name)}{chr(96)}.* TO '{user}'@'%';")
        with pymysql.connect(host='127.0.0.1',port=lab.MYSQL_PORT,user=user,password=passwd,database=name,
                charset='utf8mb4',init_command="SET time_zone='+00:00'") as db,db.cursor() as cur:
            backup.restore_rows(db,obj)
            lab.admin(backup.event_definitions(),name)
            verify_data(db)
            cur.execute('SET SESSION information_schema_stats_expiry=0')
            cur.execute("SELECT table_name,auto_increment FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND auto_increment IS NOT NULL")
            assert dict(cur.fetchall())==obj['next']
            assert backup.read_tables(cur)==obj['tables']
        backup.LOCAL=lab.LOCAL
        backup.restore_files(obj,name)
    finally:
        lab.admin(f"DROP USER '{user}'@'%';")
    result={'created':obj['created'],'sha256':hashlib.sha256(ARCHIVE.read_bytes()).hexdigest(),'restored':name,
        'autoincrementChecked':len(obj['next']),'filesChecked':len(obj['uploads']),'orphanChecks':137,
        'ledger':'verified','allRowsEqual':True,'rows':{t:len(v['rows']) for t,v in obj['tables'].items()}}
    lab.write_json(EVIDENCE/(name+'.json'),result)
    print("Restored and verified",name,backup.summary(obj))
if __name__=='__main__':
    for command in sys.argv[1:]: {'freeze':freeze,'restore':restore,'verify':verify}[command]()
