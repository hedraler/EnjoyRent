"""Matched indexed SQL, same MySQL server, same keys and rows. No service runtime tables are used."""
from __future__ import annotations
import json,threading,time,sys,random,hashlib,re,collections
from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack
import lab,layout,runner,checkpoint
from measure_search import stats

NAME='ms_bench_shards'
OUT=checkpoint.EVIDENCE.parent/'06'
TABLES={'social_notification':('recipient_user_id','id'),'user_property_view':('user_id','property_id'),
        'user_post_view':('user_id','post_id')}
ROWS=16000+512*64
def schema():
    blocks=['CREATE TABLE IF NOT EXISTS community_post (id BIGINT PRIMARY KEY) ENGINE=InnoDB;',
    """CREATE TABLE IF NOT EXISTS bench_fixture (
        rid bigint PRIMARY KEY, uid bigint NOT NULL, num bigint NOT NULL, part INT NOT NULL,
        UNIQUE KEY uid_num(uid,num), KEY part_idx(part)) ENGINE=InnoDB;""",
    """CREATE TABLE IF NOT EXISTS shard_map (
        relation_name varchar(32) CHARACTER SET ascii NOT NULL,bucket tinyint unsigned NOT NULL,
        partition_id tinyint unsigned NOT NULL,epoch bigint unsigned NOT NULL,
        PRIMARY KEY(relation_name,bucket),CHECK(partition_id<4)) ENGINE=InnoDB;"""]
    for name in TABLES:
        raw=(layout.folder(layout.OWNERS[name])/'V001__owned_tables.sql').read_text('utf8')
        m=re.search(r'(?ms)^CREATE TABLE IF NOT EXISTS \x60'+name+'_00'+r'\x60 .*?;',raw)
        if not m:raise ValueError(name)
        for dest in [name,*layout.names(name)]:
            blocks.append(m[0].replace(name+'_00',dest))
    return '\n'.join(blocks)

def info(cur,query,args=()):
    cur.execute(query,args)
    return cur.fetchone()[0]

def seed():
    runner.check()
    lab.provision(NAME)
    lab.admin(schema(),NAME)
    with lab.connect(NAME) as db,db.cursor() as c:
        db.begin()
        try:
            if not info(c,'SELECT COUNT(*) FROM bench_fixture'):
                c.execute("""INSERT INTO bench_fixture (rid,uid,num,part)
                    WITH RECURSIVE x(n) AS (SELECT 0 UNION ALL SELECT n+1 FROM x WHERE n<255),
                    items AS (SELECT a.n*256+b.n+1 AS rid FROM x a CROSS JOIN x b WHERE a.n*256+b.n<%s),
                    users AS (SELECT rid,IF(rid<=16000,1,2+((rid-16001) DIV 64)) uid,
                              IF(rid<=16000,rid,1+MOD(rid-16001,64)) num FROM items)
                    SELECT rid,uid,num,MOD(CONV(LEFT(SHA2(CAST(uid AS CHAR CHARACTER SET ascii),256),2),16,10),4) FROM users""",(ROWS,))
                c.execute('INSERT INTO community_post SELECT rid FROM bench_fixture')
                c.executemany('INSERT INTO shard_map VALUES(%s,%s,%s,1)',[(n,i,i%4) for n in TABLES for i in range(256)])
            c.execute('SELECT uid,part,COUNT(*) FROM bench_fixture GROUP BY uid,part')
            users=c.fetchall()
            assert len(users)==513 and all(part==layout.bucket(uid)%4 and n==(16000 if uid==1 else 64) for uid,part,n in users)
            for name,(uid,obj) in TABLES.items():
                for index,table in enumerate([name,*layout.names(name)]):
                    tail='' if not index else ' WHERE part='+str(index-1)
                    if not info(c,'SELECT COUNT(*) FROM '+table):
                        if name=='social_notification':
                            c.execute(f"""INSERT INTO {table}(id,recipient_user_id,actor_user_id,kind,property_id,source_event_id,created_at,read_at)
                                SELECT rid,uid,990001,'LIKE',num,CONCAT('bench_',rid),
                                TIMESTAMPADD(SECOND,rid,'2026-01-01'),IF(MOD(rid,3)=0,'2026-11-01',NULL) FROM bench_fixture"""+tail)
                        else:
                            c.execute(f"INSERT INTO {table} SELECT uid,num,TIMESTAMPADD(SECOND,rid,'2026-01-01') FROM bench_fixture"+tail)
                    assert info(c,'SELECT COUNT(*) FROM '+table)==info(c,'SELECT COUNT(*) FROM bench_fixture'+tail)
                for index,part in enumerate(layout.names(name)):
                    eq=f'a.{uid}=b.{uid} AND a.{obj}=b.{obj}'
                    c.execute("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=%s",(name,))
                    same=' AND '.join(f'a.{col}<=>b.{col}' for col, in c.fetchall())
                    assert not info(c,f"""SELECT COUNT(*) FROM {part} a LEFT JOIN {name} b ON {eq}
                         LEFT JOIN bench_fixture f ON f.uid=a.{uid} AND f.num=a.{obj if name!='social_notification' else 'property_id'}
                         WHERE b.{uid} IS NULL OR NOT({same}) OR f.part<>{index} OR f.part IS NULL""")
                print(name,'all rows and routing equal',flush=True)
            db.commit()
        finally:db.rollback()
    lab.admin('ANALYZE TABLE '+','.join(x for t in TABLES for x in (t,*layout.names(t)))+';',NAME)
def counters():
    raw=lab.admin("""SELECT 'sql',SUM(COUNT_STAR),SUM(SUM_ROWS_EXAMINED)
          FROM performance_schema.events_statements_summary_by_user_by_event_name
          WHERE USER='ms_bench_shards' AND EVENT_NAME='statement/sql/select';
        SELECT OBJECT_NAME,COUNT_FETCH,0 FROM performance_schema.table_io_waits_summary_by_table
          WHERE OBJECT_SCHEMA='ms_bench_shards';""")
    return {name:(int(n),int(m)) for line in raw.splitlines() for name,n,m in [line.split('\t')]}

def sample(logical,mode,scenario):
    uid,obj=TABLES[logical]
    offset=12000 if scenario=='deep' else 0
    hot=scenario!='spread'
    queries=[1]*144 if hot else [2+((67*i)%512) for i in range(144)]
    local=threading.local()
    connections=[]
    def work(user):
        if not hasattr(local,'db'):
            local.db=lab.connect(NAME)
            connections.append(local.db)
        t0=time.perf_counter_ns()
        with local.db.cursor() as c:
            try:
                table=logical
                if mode=='sharded':
                    idx=info(c,"SELECT partition_id FROM shard_map WHERE relation_name=%s AND bucket=%s FOR SHARE",(logical,layout.bucket(user)))
                    table=layout.partition(logical,idx)
                if logical=='social_notification':
                    text=f"""SELECT id,kind,read_at,property_id,created_at FROM {table}
                       WHERE {uid}=%s AND kind='LIKE' ORDER BY created_at DESC,id DESC LIMIT 20 OFFSET %s"""
                else:
                    text=f"SELECT {obj},viewed_at FROM {table} WHERE {uid}=%s ORDER BY {obj} DESC LIMIT 20 OFFSET %s"
                c.execute(text,(user,offset))
                result=c.fetchall()
                assert len(result)==20
                local.db.commit()
            except Exception:
                local.db.rollback()
                raise
        elapsed=(time.perf_counter_ns()-t0)/1e6
        digest=hashlib.sha256(json.dumps(result,default=str).encode()).hexdigest()
        return dict(user=user,table=table,ms=round(elapsed,3),status=200,digest=digest)
    try:
        with ThreadPoolExecutor(max_workers=4) as pool:
            list(pool.map(work,queries[:24]))
            start=counters()
            stamp=time.perf_counter()
            rows=list(pool.map(work,queries[24:]))
            duration=time.perf_counter()-stamp
            end=counters()
    finally:
        for conn in connections:conn.close()
    fetch={k:v[0]-start[k][0] for k,v in end.items() if k in start and k!='sql' and v[0]>start[k][0]}
    routed=set(x['table'] for x in rows)
    assert set(fetch)==routed|({'shard_map'} if mode=='sharded' else set()),fetch
    assert len(routed)==(4 if mode=='sharded' and not hot else 1)
    sql=end['sql'][0]-start['sql'][0]
    assert sql==len(rows)*(1+(mode=='sharded')),(sql,mode)
    counts=stats(rows,duration)
    counts.update(warmup=24,scenario=scenario,offset=offset,concurrency=4,sql=sql,
        examined=end['sql'][1]-start['sql'][1],fetchRows=fetch,physicalTablesInBatch=len(routed),physicalTablesPerRequest=1)
    return dict(metrics=counts,records=rows)

def run():
    runner.check()
    results={}
    with lab.connect(NAME) as d,d.cursor() as c:
        c.execute('SELECT part,COUNT(*),COUNT(DISTINCT uid) FROM bench_fixture GROUP BY part ORDER BY part')
        distribution=[dict(part=p,rows=n,users=u) for p,n,u in c.fetchall()]
    report=dict(distribution=distribution,hotUserPart=layout.bucket(1)%4,sameRows=ROWS,hotRows=16000,
                mode='matched indexed MySQL queries, real routing lock included, no HTTP',results=results)
    for table in TABLES:
        results[table]={}
        for i,scenario in enumerate(['spread','hot','deep']):
            runner.check()
            modes=('sharded','single') if i==1 else ('single','sharded')
            batch={mode:sample(table,mode,scenario) for mode in modes}
            assert all(a['user']==b['user'] and a['digest']==b['digest'] for a,b in zip(batch['single']['records'],batch['sharded']['records'],strict=True))
            results[table][scenario]=batch
            print(table,scenario,'identical','p95',*(batch[k]['metrics']['p95'] for k in ['single','sharded']),flush=True)
            lab.write_json(OUT/'shards-comparison.json',report)

if __name__=='__main__':
    for action in sys.argv[1:]:{'seed':seed,'run':run}[action]()
