"""Move one 8-bit bucket online by taking the same routing lock as the application.
Exercise only on the owned laboratory copies. Never restore a stale copy after live writes.
"""
import collections,hashlib,json,sys,time
from layout import OWNERS,SHARDS,partition,bucket
import lab,runner
from checkpoint import EVIDENCE

def hash_rows(rows):
    return hashlib.sha256(json.dumps(rows,default=str,ensure_ascii=False).encode()).hexdigest()

def move(env,name,user,destination):
    runner.check()
    if env not in lab.ENVS or name not in SHARDS or destination not in range(4):raise ValueError()
    key=SHARDS[name]
    slot=bucket(user)
    expr=f'CONV(LEFT(SHA2(CAST({key} AS CHAR CHARACTER SET ascii),256),2),16,10)+0=%s'
    order='id' if name=='social_notification' else 'user_id,'+('post_id' if name=='user_post_view' else 'property_id')
    dbname='ms_'+env+'_'+OWNERS[name]
    start=time.monotonic()
    with lab.connect(dbname) as db,db.cursor() as cur:
        cur.execute("SET SESSION innodb_lock_wait_timeout=5")
        db.begin()
        try:
            cur.execute('SELECT partition_id,epoch FROM shard_map WHERE relation_name=%s AND bucket=%s FOR UPDATE',(name,slot))
            current,epoch=cur.fetchone()
            source=partition(name,current)
            target=partition(name,destination)
            if source==target:raise ValueError('No route change requested')
            cur.execute(f'SELECT * FROM {source} WHERE {expr} ORDER BY {order} FOR UPDATE',(slot,))
            rows=cur.fetchall()
            if not rows:raise RuntimeError('Expected a nonempty test bucket')
            cur.execute(f'SELECT 1 FROM {target} WHERE {expr} LIMIT 1 FOR UPDATE',(slot,))
            if cur.fetchone():raise RuntimeError('Destination bucket occupied')
            cur.execute(f'INSERT INTO {target} SELECT * FROM {source} WHERE {expr}',(slot,))
            cur.execute(f'SELECT * FROM {target} WHERE {expr} ORDER BY {order}',(slot,))
            if cur.fetchall()!=rows:raise RuntimeError('Mismatch before switch')
            cur.execute('UPDATE shard_map SET partition_id=%s,epoch=epoch+1 WHERE relation_name=%s AND bucket=%s AND epoch=%s',
                        (destination,name,slot,epoch))
            if cur.rowcount!=1:raise RuntimeError('Stale migration')
            cur.execute(f'DELETE FROM {source} WHERE {expr}',(slot,))
            if cur.rowcount!=len(rows):raise RuntimeError('Source count changed')
            db.commit()
        except BaseException:
            db.rollback()
            raise
    return dict(logical=name,bucket=slot,route=destination,prior=current,epoch=epoch+1,count=len(rows),
                digest=hash_rows(rows),ms=round((time.monotonic()-start)*1000,3))
def exercise(env):
    evidence={}
    for name,key in SHARDS.items():
        samples=[]
        with lab.connect('ms_'+env+'_'+OWNERS[name]) as db,db.cursor() as cur:
            for i in range(4):
                cur.execute(f'SELECT {key},COUNT(*) FROM {partition(name,i)} GROUP BY {key}')
                samples.extend((i,user,n) for user,n in cur.fetchall())
            for part,user,count in samples:
                cur.execute("SELECT partition_id FROM shard_map WHERE relation_name=%s AND bucket=%s",(name,bucket(user)))
                assert cur.fetchone()==(part,)
        part,user,_=max(samples,key=lambda x:x[2])
        out=move(env,name,user,(part+1)%4)
        back=move(env,name,user,part)
        assert out['digest']==back['digest'] and out['epoch']+1==back['epoch']
        evidence[name]={'forward':out,'back':back,'rows':[sum(n for j,_,n in samples if i==j) for i in range(4)],
            'hottest':max(n for _,_,n in samples),'userCount':len(samples)}
        print(name,out['count'],'moved, verified, rolled back')
    path=EVIDENCE.parent/'02'
    path.mkdir(exist_ok=True)
    lab.write_json(path/('shards-'+env+'.json'),evidence)
if __name__=='__main__':exercise(sys.argv[1])
