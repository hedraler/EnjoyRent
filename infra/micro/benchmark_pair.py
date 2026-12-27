"""Compare the legacy snapshot with the microservice gateway on the same populated fixture.

Only bench is addressed. No cloud endpoints. Only hashes, public synthetic IDs and counts leave memory.
"""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import secrets
import sys
import threading
import time
import uuid

import lab
import psutil
import requests

import deploy
import measure
import measure_search
import runner
import search_fixture as fixture
import verify_independence as runtime

BASE = {'old': 'http://127.0.0.1:23889', 'new': 'http://127.0.0.1:24400'}
ROUTES = dict(search='/api/posts', discovery='/api/discovery/posts', me='/api/me',
              activity='/api/activity-notifications', favorites='/api/favorites',
              agentInventory='/api/rent-assistant/inventory')
ORDER = ('user', 'property', 'wallet', 'trade', 'message', 'promotion', 'search', 'gateway')
LEGACY = runner.REGISTRY / 'bench-legacy.json'
DEST = runtime.DEST / 'paired-http'
WORKER = threading.local()


def exclusive():
    runner.check()
    if lab.PROJECT != 'er-ms-261218' or fixture.LEGACY_PORT != 23889 or runner.port('bench', 'gateway') != 24400:
        raise RuntimeError('Unexpected benchmark addresses')
    if any(deploy.running(e) for e in ('dev', 'test', 'exercise')) or not runtime.closed(23888):
        raise RuntimeError('Stop the other managed deployments before comparing')


def content():
    exclusive()
    expected = json.loads((runtime.DEST / 'posts-12908.json').read_text('utf8'))
    result = {}
    for name in (fixture.BASE, fixture.PROMO):
        with lab.connect(name) as db, db.cursor() as c:
            c.execute('SELECT id,author_user_id,title,body,photo_ids_json,status,created_at,cooperation_id FROM community_post ORDER BY id')
            articles = c.fetchall()
            result[name] = dict(count=len(articles), sha256=hashlib.sha256(json.dumps(articles, default=str).encode()).hexdigest())
    assert result == expected and result[fixture.BASE] == result[fixture.PROMO]
    return result


def start():
    content()
    deploy.infra()
    if not runner.owned(LEGACY):
        fixture.legacy('start')
    for service in ORDER:
        runner.start('bench', service)
    ready()


def ready():
    exclusive()
    assert runner.owned(LEGACY) and not runtime.closed(23889)
    assert all(runner.owned(runner.path('bench', s)) and runner.ready('bench', s) for s in ORDER)
    measure_search.ready(12908)
    print('Ready: original on 23889 and services on 24400, 12908 matched ES documents', flush=True)


def stop():
    # Never stop an old application's process by port.
    fixture.legacy('stop')
    for service in reversed(ORDER):
        runner.stop(runner.path('bench', service))
    if not all(runtime.closed(p) for p in [23889] + [runner.port('bench', s) for s in ORDER]):
        raise RuntimeError('Bench listeners still active')
    print('Comparison servers off', flush=True)


def cpu_inventory():
    handles = {'old': runner.owned(LEGACY), **{s: runner.owned(runner.path('bench', s)) for s in ORDER}}
    return dict(logicalCpu=psutil.cpu_count(), ramBytes=psutil.virtual_memory().total,
                availableBytes=psutil.virtual_memory().available,
                rssBytes={k: h.memory_info().rss for k, h in handles.items()},
                pids={k: h.pid for k, h in handles.items()})


def run(action):
    if action == 'stop':
        return stop()
    runner.check()
    if action == 'start':
        return start()
    if action == 'check-words':
        ready()
        proof = content()
        out = DEST / ('cards-' + datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-') + secrets.token_hex(4) + '.json')
        measure_search.probe('promotion', destination=out)
        assert proof == content()
        print('Compared full cards and rankings:', out.name)
        return
    if action == 'all':
        if runner.owned(LEGACY) or deploy.running('bench'):
            raise RuntimeError('Use run with an existing pair')
        try:
            start()
            return benchmark('run')
        finally:
            stop()
    return benchmark(action)


def main():
    if not __debug__:
        raise RuntimeError('Enable assertions')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['all', 'start', 'prepare', 'run', 'check-words', 'stop'])
    with deploy.operation_lock():
        run(parser.parse_args().action)


def digest(value):
    raw = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':'))
    return hashlib.sha256(raw.encode('utf8')).hexdigest()


def request(which, path, account=None, method='GET', body=None, params=None):
    if not hasattr(WORKER, 'local'):
        WORKER.local = requests.Session()
        WORKER.local.trust_env = False
    headers = {'Authorization': 'Bearer ' + account['accessToken']} if account else {}
    return WORKER.local.request(method, BASE[which] + path, params=params, json=body, headers=headers,
                                timeout=32, allow_redirects=False)


def success(response):
    if response.status_code != 200 or response.json().get('code') != 0:
        raise RuntimeError('Unexpected benchmark HTTP ' + str(response.status_code))
    return response.json().get('data')


@contextmanager
def logged_in():
    accounts = {}
    try:
        for which in BASE:
            sessions = accounts[which] = {}
            for role in ('tenant', 'owner'):
                runner.check()
                payload = dict(username='demo_' + role, password=lab.config()['DEMO_PASSWORD'])
                sessions[role] = success(request(which, '/api/auth/login', method='POST', body=payload))
                assert role.upper() in success(request(which, '/api/me', sessions[role]))['roles']
        yield accounts
    finally:
        runner.check()
        errors = []
        for which, sessions in accounts.items():
            for session in sessions.values():
                logged = request(which, '/api/auth/logout', method='POST', body={'refreshToken': session['refreshToken']})
                if logged.status_code != 200 or request(which, '/api/me', session).status_code != 401:
                    errors.append(which)
        if errors:
            raise RuntimeError('Verify logout for each benchmark session')


def prepare(accounts, report):
    # Real user actions with deterministic business keys. Each side is allowed to create its own timestamps.
    candidates = []
    for which in BASE:
        page = success(request(which, '/api/posts', params={'q': '地铁通勤', 'size': 12}))
        candidates.append([item['id'] for item in page['items'][:4]])
    assert len(candidates[0]) == 4 and candidates[0] == candidates[1]
    for which, sessions in accounts.items():
        step = report[which] = {'posts':candidates[0], 'comments':[], 'favoriteChanges':0, 'requests':[]}
        me = sessions['tenant']
        selected = success(request(which, '/api/favorites', me))
        previous = {row['id'] for row in selected['items']}
        if not previous.issubset(set(candidates[0])):
            raise RuntimeError('Bench contains unrelated favorites')
        for pid in candidates[0]:
            runner.check()
            if pid not in previous:
                result = request(which, '/api/favorites/' + str(pid), me, method='PUT')
                success(result)
                step['favoriteChanges'] += 1
                step['requests'].append(result.headers.get('X-Request-ID'))
                time.sleep(.06)
        for i in range(4):
            runner.check()
            ident = str(uuid.uuid5(uuid.NAMESPACE_URL, 'erms-bench-comments-20261218-' + str(i)))
            payload = dict(body='隔离对照样本，朝南的房间可以摆几张书桌？' + str(i+1), requestId=ident,
                           replyToCommentId=None)
            result = request(which, '/api/properties/2/comments', me, method='POST', body=payload)
            step['comments'].append(success(result)['id'])
            step['requests'].append(result.headers.get('X-Request-ID'))
            time.sleep(.16)
        until = time.monotonic() + 75
        while True:
            runner.check()
            data = success(request(which, '/api/activity-notifications', sessions['owner']))
            if data['total'] == 4:
                assert [item['commentId'] for item in data['items']] == list(reversed(step['comments']))
                assert all(item['propertyAvailable'] and not item['commentDeleted'] and item['body'] for item in data['items'])
                break
            if time.monotonic() > until:
                raise RuntimeError('Expected 4 visible comment notifications for ' + which)
            time.sleep(.5)
        selected = success(request(which, '/api/favorites', me))
        assert selected['total'] == 4
        # CommunityPostMapper.favorites specifies descending post IDs, independent of collection time.
        assert [item['id'] for item in selected['items']] == sorted(candidates[0], reverse=True)
        print('Verified visible favorites / notifications', which, selected['total'], data['total'], flush=True)
    assert report['old']['comments'] == report['new']['comments']


def get_case(which, sessions, case, index):
    path = ROUTES[case]
    params = {'q': measure.QUERY[index % len(measure.QUERY)]} if case == 'search' else (
              {'after': 0} if case == 'agentInventory' else None)
    actor = None if case in ('search','discovery') else sessions['owner' if case == 'activity' else 'tenant']
    return request(which, path, actor, params=params)


def comparable(case, data):
    if case == 'activity':
        return {**data, 'items': [{k: v for k, v in row.items() if k not in {'createdAt'}}
                                  for row in data['items']]}
    return data


def difference(a, b, key=''):
    if type(a) != type(b):
        return {key + '#type'}
    if isinstance(a, dict):
        values = {key+'.'+k+'#absent' for k in a.keys() ^ b.keys()}
        for k in a.keys() & b.keys():
            values |= difference(a[k], b[k], key + '.' + k)
        return values
    if isinstance(a, list):
        values = {key+'#length'} if len(a) != len(b) else set()
        for first, second in zip(a, b):
            values |= difference(first, second, key + '[]')
        return values
    return {key} if a != b else set()


def parity(accounts):
    result = {}
    for case in ROUTES:
        result[case] = []
        for index in range(len(measure.QUERY) if case == 'search' else 1):
            runner.check()
            old, new = [success(get_case(which, accounts[which], case, index)) for which in BASE]
            a, b = comparable(case, old), comparable(case, new)
            fields = sorted(difference(a, b))
            count = old.get('total', len(old.get('items', old.get('units', [])))) if isinstance(old,dict) else len(old)
            result[case].append(dict(count=count, old=digest(a), new=digest(b), differences=fields,
                                     timestampDifferences=sorted(difference(old,new) - set(fields))))
            if fields:
                print('Difference', case, index, fields[:12], flush=True)
    return result


def counters(which):
    users = [fixture.BASE] if which == 'old' else ['ms_bench_' + s for s in lab.SERVICES]
    raw = lab.admin("""SELECT USER, sum(COUNT_STAR), sum(SUM_ROWS_EXAMINED)
          FROM performance_schema.events_statements_summary_by_user_by_event_name
          WHERE USER IN (""" + ','.join("'" + s + "'" for s in users) + """)
            AND EVENT_NAME IN ('statement/sql/select','statement/sql/delete','statement/sql/insert',
                'statement/sql/replace','statement/sql/update','statement/sql/insert_select',
                'statement/sql/delete_multi','statement/sql/update_multi','statement/sql/replace_select')
          GROUP BY USER""")
    result = {u: (int(n), int(r)) for u,n,r in (row.split('\t') for row in raw.splitlines())}
    assert set(result) == set(users)
    return result


def series(which, sessions, case, expected):
    def sample(i):
        stamp = time.perf_counter_ns()
        try:
            reply = get_case(which, sessions, case, i)
            elapsed = round((time.perf_counter_ns() - stamp) / 1e6, 3)
            data = reply.json()
            check = expected[i % len(expected)][which]
            return dict(ms=elapsed, status=reply.status_code, ok=data.get('code') == 0,
                        matches=digest(comparable(case, data.get('data'))) == check,
                        request=reply.headers.get('X-Request-ID'))
        except (ValueError, TypeError, requests.RequestException):
            return dict(ms=round((time.perf_counter_ns() - stamp) / 1e6, 3), status=0, ok=False, matches=False)
    runner.check()
    with ThreadPoolExecutor(max_workers=4) as pool:
        warmup = list(pool.map(sample, range(12)))
        before = counters(which)
        start = time.perf_counter()
        rows = list(pool.map(sample, range(108)))
        elapsed = time.perf_counter() - start
        after = counters(which)
    runner.check()
    delta = {key: [a-b for a,b in zip(after[key],val)] for key,val in before.items()}
    assert min(min(row) for row in delta.values()) >= 0
    metrics = measure_search.stats(rows, elapsed)
    metrics.update(sql=sum(r[0] for r in delta.values()), examined=sum(r[1] for r in delta.values()),
                   badResults=sum(not r['ok'] or not r['matches'] for r in rows),
                   failedWarmup=sum(not r['ok'] or not r['matches'] or r['status'] != 200 for r in warmup))
    print(which, case, metrics, flush=True)
    return dict(metrics=metrics, duration=elapsed, delta=delta, rows=rows)


def benchmark(action):
    runner.check()
    ready()
    ident = datetime.now(timezone.utc).strftime('%Y%m%dT%H%M%SZ-') + secrets.token_hex(5)
    folder = DEST / ident
    folder.mkdir(parents=True)
    out = folder / 'summary.json'
    result = dict(id=ident, mode=action, fixture=content(), started=cpu_inventory(), passed=False,
                  samplesPerRound=108, warmup=12, concurrency=4, timings='HTTP to full body',
                  sqlScope='per-user performance_schema, includes background statements', writes={}, rounds=[])
    print('Paired comparison', ident, flush=True)
    try:
        with logged_in() as both:
            prepare(both, result['writes'])
            result['parity'] = parity(both)
            if any(r['differences'] for probes in result['parity'].values() for r in probes):
                raise RuntimeError('Inspect field-level differences')
            if action == 'run':
                outputs = {case: {'old': [], 'new': []} for case in ROUTES}
                for sequence in [('old', 'new'), ('new', 'old')]:
                    round_data = dict(order=sequence, metrics={})
                    result['rounds'].append(round_data)
                    for case in ROUTES:
                        values = round_data['metrics'][case] = {}
                        for which in sequence:
                            series_data = series(which, both[which], case, result['parity'][case])
                            metrics = values[which] = series_data['metrics']
                            outputs[case][which].append(series_data)
                            lab.write_json(folder / f'{len(result["rounds"])}-{case}-{which}.json', series_data)
                            lab.write_json(out, result)
                            if metrics['failures'] or metrics['badResults'] or metrics['failedWarmup']:
                                raise RuntimeError('Inspect response parity in ' + case)
                combined = result['combined'] = {}
                for case, pair in outputs.items():
                    combined[case] = {}
                    for which, samples in pair.items():
                        metrics = measure_search.stats([row for s in samples for row in s['rows']],
                                                       sum(s['duration'] for s in samples))
                        metrics.update({k: sum(s['metrics'][k] for s in samples)
                                        for k in ('sql','examined','badResults','failedWarmup')})
                        combined[case][which] = metrics
                assert parity(both) == result['parity']
        runner.check()
        assert result['fixture'] == content()
        result['ended'] = cpu_inventory()
        assert result['started']['pids'] == result['ended']['pids']
        result.update(passed=True)
        print('PASS',ident,flush=True)
    finally:
        lab.write_json(out, result)


if __name__ == '__main__':
    main()
