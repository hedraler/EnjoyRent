"""Real crash after acknowledged Elasticsearch update but before receipt transaction commit.

No backdoor or injected response. A separate reader holds only the checkpoint rows of
one new synthetic post. Observe the new external version, stop only the registered
search worker and verify the previous committed checkpoint before releasing the lock.
"""
import re
import sys
import time
import uuid
import broker_progress
import elastic
import lab
import runner
from trade_test import TestLab, action, wait_for
from checkpoint import EVIDENCE


def run(env):
    assert env in lab.ENVS
    runner.check()
    rec=runner.path(env,'search')
    proc=runner.owned(rec)
    assert proc and runner.ready(env,'search')
    t=TestLab(env)
    es=elastic.session(env)
    folder=EVIDENCE.parent/'06'/'search-recovery'
    folder.mkdir(exist_ok=True)
    tag=uuid.uuid4().hex
    out=folder/f'{env}-{tag}.json'
    result=dict(env=env,passed=False,steps=t.client.out)
    q=lambda sql,*args:t.sql('search',sql,*args)
    def entry(key):
        return q("SELECT COUNT(*) FROM event_receipt WHERE source='promotion' AND event_id=%s",key)[0][0]
    def external(name):
        assert re.fullmatch('erms-'+env+'-posts-[a-z0-9_-]+',name)
        r=es.get(elastic.BASE+'/'+name+'/_doc/'+str(pid),timeout=5)
        r.raise_for_status()
        row=r.json()
        source=row['_source']
        if not source['visible']: assert 'body' not in source and 'title' not in source
        return dict(version=source['version'],external=row['_version'],visible=source['visible'])
    def versions():
        return q("""SELECT g.generation,c.version,c.visible FROM index_generation g
               LEFT JOIN index_checkpoint c ON c.generation=g.generation AND c.object_id=%s
               WHERE g.kind='posts' AND g.phase IN ('LIVE','STANDBY') ORDER BY g.started_at DESC""",pid)
    def visible():
        data=t.call('posts?q='+word)
        assert data['total']==len(data['items'])
        return [item['id'] for item in data['items']]
    word='绿窗'+tag[:10]
    try:
        p=t.post('posts',body=dict(title=word,body='本地测试的窗台采光样本',photoFileIds=[],
                 province='浙江省',city='杭州市',district='西湖区'))
        pid=p['id']
        print('search sample',env,pid,flush=True)
        original=f'POST_CREATED_{pid}_1'
        withdrawn=f'POST_RANK_CHANGED_{pid}_2'
        result.update(post=pid,source=original,withdrawal=withdrawn)
        wait_for(lambda:entry(original)==1)
        wait_for(lambda:visible()==[pid])
        before=versions()
        assert before and all((v,shown)==(1,1) for _,v,shown in before)
        name=before[0][0]
        assert external(name)==dict(version=1,external=2,visible=True)
        result['before']=before
        with lab.connect('ms_'+env+'_search') as connection,connection.cursor() as cursor:
            try:
                for gen,_,_ in sorted(before):
                    cursor.execute("SELECT version FROM index_checkpoint WHERE generation=%s AND object_id=%s FOR UPDATE",(gen,pid))
                    assert cursor.fetchone()==(1,)
                start=time.perf_counter()
                t.post('posts/%s/hide'%pid,body=action(p))
                result['request']=t.client.out[-1]['request']
                wait_for(lambda:external(name)['version']==2,25)
                assert entry(withdrawn)==0
                assert runner.owned(rec).pid==proc.pid
                runner.stop(rec)
                result['haltAfterMs']=round(1000*(time.perf_counter()-start),2)
                assert not runner.owned(rec)
                result['uncommitted']=dict(generation=name,es=external(name),sql=versions(),receipts=entry(withdrawn))
                assert result['uncommitted']['es']==dict(version=2,external=3,visible=False)
                assert versions()==before and not entry(withdrawn)
            finally:
                connection.rollback()
        t.call('posts?q='+word,status=503)
        result['pending']=broker_progress.group(env,'search')
        since=time.perf_counter()
        runner.start(env,'search')
        assert runner.owned(rec).pid!=proc.pid
        healthy=time.perf_counter()
        wait_for(lambda:entry(withdrawn)==1,120)
        result.update(readyMs=round(1000*(healthy-since),2),recoveredMs=round(1000*(time.perf_counter()-since),2))
        after=versions()
        assert len(after)==len(before) and all((v,shown)==(2,0) for _,v,shown in after)
        assert all(external(g)==dict(version=2,external=3,visible=False) for g,_,_ in after)
        assert visible()==[]
        result['after']=after
        replay='Replay_'+uuid.uuid4().hex
        with lab.connect('ms_'+env+'_promotion') as source,source.cursor() as c:
            c.execute("""UPDATE domain_event_outbox SET status='PENDING',sent_at=NULL
                WHERE event_id=%s AND aggregate_id=%s AND event_type='POST_RANK_CHANGED' AND status='SENT'""",
                (withdrawn,pid))
            assert c.rowcount==1
            c.execute("""INSERT INTO domain_event_outbox(event_id,event_type,schema_version,aggregate_type,
                    aggregate_id,aggregate_version,payload_json,delivery_channel)
                SELECT %s,event_type,schema_version,aggregate_type,aggregate_id,aggregate_version,payload_json,delivery_channel
                  FROM domain_event_outbox WHERE event_id=%s AND aggregate_id=%s AND aggregate_version=1""",(replay,original,pid))
            assert c.rowcount==1
            c.execute("INSERT INTO fact_trace VALUES(%s,%s)",(replay,str(uuid.uuid4())))
            source.commit()
        wait_for(lambda:entry(replay)==1)
        wait_for(lambda:t.sql('promotion',"SELECT status FROM domain_event_outbox WHERE event_id=%s",withdrawn)==(('SENT',),))
        end=time.monotonic()+70
        while True:
            stats=broker_progress.group(env,'search')
            if not stats['pending'] and not stats['inFlight']:break
            assert time.monotonic()<end
            time.sleep(1)
        assert visible()==[] and versions()==after and entry(withdrawn)==1 and entry(original)==1
        assert all(external(g)==dict(version=2,external=3,visible=False) for g,_,_ in after)
        t.call('posts/'+str(pid),status=404)
        result.update(passed=True,delayed=replay,duplicates=0,withdrawnExposed=0,drained=stats)
    finally:
        runner.check()
        if not runner.owned(rec):runner.start(env,'search')
        es.close()
        for person in t.people.values():t.client.logout(person['refreshToken'])
        lab.write_json(out,result)
        print('PROOF',out.name,flush=True)
    print('CRASH_RECOVERED',pid,result['readyMs'],result['recoveredMs'])

if __name__=='__main__':
    if not __debug__:raise RuntimeError('Enable checks')
    run(sys.argv[1])
