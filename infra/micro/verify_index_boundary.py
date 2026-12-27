"""Change a previous object while a standby generation is catching up.

Pause only search delivery. Hold a missing checkpoint for a newly created sample in
the standby generation, observe the ES acknowledgement, then withdraw the first
sample. A valid rollback must detect this change before alias activation without MQ.
"""
from __future__ import annotations

from concurrent.futures import ThreadPoolExecutor
import re
import sys
import time
import uuid

import elastic
import lab
import protected_state
import runner
from checkpoint import EVIDENCE
from deploy import operation_lock
from trade_test import TestLab, action, wait_for


def verify(env):
    if not __debug__ or env not in lab.ENVS:
        raise ValueError("Use the dedicated deployment with assertions enabled")
    runner.check()
    protected_state.verify(env)
    for name in runner.JAVA:
        if not runner.owned(runner.path(env, name)) or not runner.ready(env, name):
            raise RuntimeError("Expected a healthy registered deployment")
    tag = uuid.uuid4().hex
    directory = EVIDENCE.parent / '06' / 'index-boundary'
    directory.mkdir(exist_ok=True)
    output = directory / (env + '-' + tag + '.json')
    home = lab.LOCAL / env
    pause = home / 'search.paused'
    if pause.exists():
        raise RuntimeError('Resume the existing search experiment first')
    t = TestLab(env)
    session = elastic.session(env)
    result = dict(environment=env, passed=False, http=t.client.out)
    prefix = 'erms-' + env + '-posts'
    cleanup = {}

    def post(word):
        item = t.post('posts', body=dict(title=word, body='本机索引切换测试', photoFileIds=[],
                      province='浙江省', city='杭州市', district='西湖区'))
        cleanup[item['id']] = item
        return item['id']

    def hide(pid):
        t.post('posts/%d/hide' % pid, body=action(cleanup[pid]))
        del cleanup[pid]

    def alias():
        r = session.get(elastic.BASE + '/_alias/' + prefix, timeout=4, allow_redirects=False)
        r.raise_for_status()
        name, = r.json()
        assert re.fullmatch(prefix + '-[a-f0-9-]{12}', name)
        return name

    def doc(name, pid):
        r = session.get(elastic.BASE + '/' + name + '/_doc/' + str(pid), timeout=4, allow_redirects=False)
        if r.status_code == 404:
            return None
        r.raise_for_status()
        source = r.json()['_source']
        assert source['id'] == pid
        if not source['visible']:
            assert not {'title', 'body'}.intersection(source)
        return [source['version'], source['visible']]

    def received(key):
        return t.sql('search', "SELECT COUNT(*) FROM event_receipt WHERE source='promotion' AND event_id=%s", key)[0][0]

    def query(word):
        page = t.call('posts?q=' + word)
        assert page['total'] == len(page['items'])
        return [item['id'] for item in page['items']]

    def checkpoint(name, pid):
        return t.sql('search', 'SELECT version, visible FROM index_checkpoint WHERE generation=%s AND object_id=%s',
                     name, pid)

    try:
        word = '春窗' + tag[:10]
        first = post(word)
        wait_for(lambda: received('POST_CREATED_%d_1' % first) == 1)
        wait_for(lambda: query(word) == [first])
        prior = alias()
        live = t.post('admin/search/posts/rebuild', 'admin', {})
        assert alias() == live and live != prior
        assert t.sql('search', "SELECT generation FROM index_generation WHERE kind='posts' AND phase='STANDBY' "
                     "ORDER BY synced_at DESC LIMIT 1") == ((prior,),)
        assert checkpoint(prior, first) == ((1, 1),) and doc(prior, first) == [1, True]
        result.update(first=first, standby=prior, live=live)
        with pause.open('x', encoding='ascii') as f:
            f.write(tag)
        second = post('晚窗' + tag[:10])
        result['second'] = second
        newer = 'POST_CREATED_%d_1' % second
        withdrawn = 'POST_RANK_CHANGED_%d_2' % first
        assert not received(newer) and not checkpoint(prior, second)
        log = home / 'logs/search.log'
        start = log.stat().st_size
        began = time.perf_counter()
        with ThreadPoolExecutor(max_workers=1) as executor:
            with lab.connect('ms_' + env + '_search') as db, db.cursor() as cursor:
                try:
                    cursor.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ')
                    cursor.execute('SELECT version FROM index_checkpoint WHERE generation=%s AND object_id=%s FOR UPDATE',
                                   (prior, second))
                    assert cursor.fetchone() is None
                    pending = executor.submit(t.post, 'admin/search/posts/rollback', 'admin', {})
                    wait_for(lambda: doc(prior, second) == [1, True], 8)
                    assert not pending.done() and not checkpoint(prior, second) and alias() == live
                    hide(first)
                    result['withdrawal'] = t.client.out[-1]['request']
                    assert alias() == live and doc(prior, first) == [1, True]
                    assert query(word) == [] and received(withdrawn) == 0
                    result['during'] = dict(alias=live, priorVisible=True, customerHits=0, deliveries=0)
                finally:
                    db.rollback()
            assert pending.result(timeout=16) == prior
        result['elapsedMs'] = round((time.perf_counter() - began) * 1000, 2)
        assert alias() == prior and doc(prior, first) == [2, False] and doc(prior, second) == [1, True]
        assert received(withdrawn) == received(newer) == 0 and query(word) == []
        assert checkpoint(prior, first) == ((2, 0),) and checkpoint(prior, second) == ((1, 1),)
        pattern = re.compile(r'indexBoundary kind=posts generation=' + re.escape(prior) +
                             r' pass=(\d+) from=(\d+) through=(\d+) sourceRows=(\d+) indexedRows=(\d+) match=(true|false)')

        def observations():
            with log.open('rb') as stream:
                stream.seek(start)
                return pattern.findall(stream.read().decode('utf8', errors='replace'))

        wait_for(lambda: len(observations()) >= 2)
        rounds = [dict(attempt=int(i), start=int(a), end=int(b), source=int(n), target=int(m), match=v == 'true')
                  for i, a, b, n, m, v in observations()]
        assert rounds[0]['attempt'] == 1 and not rounds[0]['match'] and rounds[-1]['match']
        assert rounds[0]['source'] == rounds[0]['target'] and rounds[0]['end'] > rounds[0]['start']
        result.update(rounds=rounds, switched=dict(alias=prior, customerHits=0, first=doc(prior, first),
                                                  second=doc(prior, second), deliveries=0))
        assert pause.read_text('ascii') == tag
        pause.unlink()
        wait_for(lambda: received(withdrawn) == received(newer) == 1, 100)
        assert doc(live, first) == [2, False] and doc(prior, first) == [2, False]
        hide(second)
        wait_for(lambda: received('POST_RANK_CHANGED_%d_2' % second) == 1, 70)
        assert doc(prior, second) == doc(live, second) == [2, False] and query(word) == []
        runner.check()
        result.update(passed=True, withdrawnEvent=withdrawn, secondEvent=newer, eachReceivedOnce=True,
                      samplesWithdrawn=2, exposed=0)
    finally:
        runner.check()
        if pause.is_file() and pause.read_text('ascii') == tag:
            pause.unlink()
        try:
            for pid in list(cleanup):
                hide(pid)
            for user in t.people.values():
                t.client.logout(user['refreshToken'])
        finally:
            session.close()
            lab.write_json(output, result)
            print('Index check', output.name, result['passed'], flush=True)
    print('Verified', env, 'events', rounds, flush=True)


if __name__ == '__main__':
    with operation_lock():
        verify(sys.argv[1])
