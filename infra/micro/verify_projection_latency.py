"""Time normal HTTP visibility and receipt insertion using new synthetic users only.

Use the local SMTP sink, offline models and the deployment lock.
Only the official business endpoints write data. The trace, consumer and checkpoint probes
read their respective service databases using separate read-only transactions.
"""
from __future__ import annotations

import argparse
from contextlib import redirect_stdout
import io
import json
import secrets
import sys
import time
import uuid

import broker_progress
import deploy
import elastic
import lab
import protected_state
import runner
from measure_projection import distribution
from verify_identity import Client, account, issue
from verify_independence import DEST

WARMUP, SAMPLES, SLEEP = 2, 16, 0.08


def until(check, seconds=35):
    limit = time.monotonic() + seconds
    while True:
        runner.check()
        result = check()
        if result:
            return result
        if time.monotonic() >= limit:
            raise TimeoutError('Observation did not converge')
        time.sleep(SLEEP)


def elapsed(start):
    return round(1000 * (time.perf_counter() - start), 2)


def stats(rows):
    report = {}
    for kind in ('follow', 'unfollow', 'post', 'withdraw'):
        selected = [r for r in rows if r['kind'] == kind and not r['warmup']]
        assert len(selected) == SAMPLES
        values = ('writeMs', 'observedMs', 'receiptMs', 'polls')
        report[kind] = {k:distribution([r[k] for r in selected]) for k in values}
    return report


def preflight(env):
    runner.check()
    if not __debug__ or env not in ('dev','test') or lab.PROJECT != 'er-ms-261218':
        raise RuntimeError('Use local dev/test only, assertions enabled')
    protected_state.verify(env)
    for name in runner.PORTS:
        if not runner.owned(runner.path(env, name)) or not runner.ready(env, name):
            raise RuntimeError('Stopped service ' + name)
    if json.loads(runner.path(env,'user').read_text('utf8')).get('mail') != 'local':
        raise RuntimeError('Local SMTP required')
    for service in ('search', 'message'):
        if (lab.LOCAL / env / (service + '.paused')).exists():
            raise RuntimeError('Consumer is paused')


def run(env):
    preflight(env)
    run_id = uuid.uuid4().hex
    runner.check()
    c = Client(env)
    health = c.request('health', '/api/agent/v1/health').json()
    assert health['index']['environment'] == env and health['vectors']=='offline'
    path = DEST / 'observed-lag' / (env + '-' + run_id + '.json')
    path.parent.mkdir(exist_ok=True)
    print('Projection observation',path.name,flush=True)
    es = elastic.session(env)
    report = dict(env=env, run=run_id, passed=False, steps=c.out, rows=[], warmup=WARMUP,
                  samples=SAMPLES, pollSleepMs=SLEEP*1000, scope='two new synthetic local SMTP users',
                  timing='before call through first matching HTTP response, polling included. '
                         'receiptMs measures event_time to receipt insertion, not commit.')
    sessions = []

    def read(service, query, *params):
        runner.check()
        assert service in ('promotion','message','search')
        with lab.connect(f'ms_{env}_{service}') as db, db.cursor() as cur:
            cur.execute('START TRANSACTION READ ONLY')
            cur.execute(query, params or None)
            result = cur.fetchall()
            db.rollback()
        return result

    def add_user():
        item = account()
        item['password'] = 'Rd7!' + secrets.token_hex(12)
        issue(c,item)
        uid = c.request('new-local-user','/api/auth/register',201,body=item).json()['data']['id']
        user = c.login(item['username'], item['password'])
        sessions.append(user)
        assert user['user']['id'] == uid
        return uid, user['accessToken']

    def offsets():
        result = {}
        for service in ('message','search'):
            def empty():
                group = broker_progress.group(env,service)
                return group if group['pending']==group['inFlight']==0 else None
            result[service] = until(empty,65)
        return result

    def trace(row, consumer, kind, obj, version):
        query = """SELECT o.event_id,o.aggregate_version,o.status FROM fact_trace t
                  JOIN domain_event_outbox o ON t.event_id=o.event_id
                  WHERE t.request_id=%s AND o.event_type=%s AND o.aggregate_id=%s"""
        def find():
            result = read('promotion',query,row['request'],kind,obj)
            assert len(result) == 1
            return result[0][0] if result[0][1:]==(version,'SENT') else None
        key = until(find)
        records = until(lambda:read(consumer,"""SELECT TIMESTAMPDIFF(MICROSECOND,event_time,processed_at) DIV 1000
            FROM event_receipt WHERE source='promotion' AND event_id=%s AND event_type=%s""",key,kind))
        (ms,), = records
        assert ms >= 0
        row.update(event=key,version=version,receiptMs=int(ms))

    def begin(kind, i, start):
        write = c.out[-1]
        row = dict(kind=kind, pair=i+1, warmup=i<WARMUP, request=write['request'],
                   writeMs=round(write['ms'],2), throughWriteMs=elapsed(start))
        assert uuid.UUID(row['request'])
        report['rows'].append(row)
        return row

    def observe(row, start, probe, immediate=False):
        count = len(c.out)
        if immediate:
            assert probe()
        else:
            until(probe)
        row.update(observedMs=elapsed(start),polls=len(c.out)-count,readRequest=c.out[-1]['request'])
        assert 1 <= row['polls'] and row['observedMs']>=row['throughWriteMs']
        if immediate:
            assert row['polls']==1

    def check_index(pid, version, visible):
        def ready():
            entries = read('search',"""SELECT c.version,c.visible FROM index_generation g
                         LEFT JOIN index_checkpoint c ON c.generation=g.generation AND c.object_id=%s
                         WHERE g.kind='posts' AND g.phase IN ('LIVE','STANDBY')""",pid)
            return entries and all(x==(version,int(visible)) for x in entries)
        until(ready)
        runner.check()
        result = es.get(elastic.BASE+f'/erms-{env}-posts/_doc/{pid}',allow_redirects=False,timeout=6)
        result.raise_for_status()
        doc = result.json()['_source']
        assert doc['version']==version and doc['visible'] is visible
        if not visible:
            assert not any(k in doc for k in ('title','body'))

    try:
        actor, a = add_user()
        recipient, b = add_user()
        assert actor != recipient
        report['syntheticIds'] = [actor,recipient]
        for service,table in [('promotion','author_card'),('message','member_card')]:
            until(lambda:read(service,'SELECT COUNT(*) FROM '+table+' WHERE id IN (%s,%s)',actor,recipient)==((2,),))
        url = f'/api/users/{recipient}/follow'

        def inbox():
            return c.request('inbox','/api/activity-notifications?category=follows&size=50',token=b).json()['data']

        def search():
            page = c.request('keyword','/api/posts',params={'q':word}).json()['data']
            assert page['total']==len(page['items'])
            return [r['id'] for r in page['items']]

        def withdraw(p):
            c.request('hide','/api/posts/'+str(p['id'])+'/hide',token=a,
                      body=dict(version=p['version'],reason='隔离测量结束'))

        report['before'] = offsets()
        assert inbox()['total']==0
        for i in range(WARMUP+SAMPLES):
            following = False
            post = None
            try:
                with redirect_stdout(io.StringIO()):
                    for active in (True,False):
                        kind = 'follow' if active else 'unfollow'
                        start = time.perf_counter()
                        if active:
                            following = True
                        c.request(kind,url,token=a,method='PUT' if active else 'DELETE')
                        following = active
                        row = begin(kind,i,start)

                        def matches():
                            page = inbox()
                            assert page['total']<=i+1 and all(r['actor']['userId']==actor for r in page['items'])
                            return page['total']==i+1 and all(r['relationship']['followsMe']==active for r in page['items'])

                        observe(row,start,matches)
                        rev = i*2 + (1 if active else 2)
                        trace(row,'message','FollowChanged',recipient,rev)
                        assert read('message',"""SELECT active,revision FROM follow_state
                            WHERE follower_user_id=%s AND followed_user_id=%s""",actor,recipient)==((int(active),rev),)
                    word = '晨庭' + uuid.uuid4().hex[:10]
                    assert not search()
                    start = time.perf_counter()
                    post = c.request('publish','/api/posts',token=a,
                            body=dict(title=word,body='本地隔离投影计时',photoFileIds=[],
                                      province='浙江省',city='杭州市',district='西湖区')).json()['data']
                    pid = post['id']
                    row = begin('post',i,start)
                    row['post'] = pid
                    observe(row,start,lambda:search()==[pid])
                    trace(row,'search','POST_CREATED',pid,1)
                    check_index(pid,1,True)
                    start = time.perf_counter()
                    withdraw(post)
                    post = None
                    row = begin('withdraw',i,start)
                    row['post'] = pid
                    observe(row,start,lambda:not search(),immediate=True)
                    trace(row,'search','POST_RANK_CHANGED',pid,2)
                    check_index(pid,2,False)
                    assert not search()
                    lab.write_json(path,report)
                print('Pair verified',i+1,'of',WARMUP+SAMPLES,flush=True)
            finally:
                runner.check()
                if following:
                    c.request('undo',url,token=a,method='DELETE')
                if post:
                    withdraw(post)
        assert inbox()['total']==SAMPLES+WARMUP
        assert read('promotion','SELECT COUNT(*) FROM user_follow WHERE follower_user_id=%s AND followed_user_id=%s',
                    actor,recipient)==((0,),)
        assert read('promotion',"SELECT COUNT(*) FROM community_post WHERE author_user_id=%s AND status='PUBLIC'",actor)==((0,),)
        assert len(set(r['event'] for r in report['rows'])) == 4*(SAMPLES+WARMUP)
        report.update(summary=stats(report['rows']),after=offsets(),remainingPublic=0,remainingFollows=0,
                      staleExposed=0, duplicateNotifications=0)
    except Exception as exc:
        report['failed']=type(exc).__name__
        raise
    finally:
        try:
            runner.check()
            for session in sessions:
                c.logout(session['refreshToken'])
            runner.check()
        finally:
            lab.write_json(path,report)
    report['passed']=True
    lab.write_json(path,report)
    print('PASS',path.name,report['summary'],flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('environment',choices=['dev','test'])
    args=parser.parse_args()
    with deploy.operation_lock():
        run(args.environment)
